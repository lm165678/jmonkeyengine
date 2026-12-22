package jme3test.sdf;

import com.jme3.app.SimpleApplication;
import com.jme3.asset.plugins.FileLocator;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.input.KeyInput;
import com.jme3.input.controls.ActionListener;
import com.jme3.input.controls.KeyTrigger;
import com.jme3.light.DirectionalLight;
import com.jme3.light.EnvironmentLight;
import com.jme3.material.Material;
import com.jme3.material.RenderState;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.post.FilterPostProcessor;
import com.jme3.post.WorldSettings;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.RenderPath;
import com.jme3.renderer.queue.RenderQueue;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.Spatial;
import com.jme3.scene.plugins.sdf.SDFGIAppState;
import com.jme3.scene.plugins.sdf.SDFGISettings;
import com.jme3.scene.plugins.sdf.SdfGenerator;
import com.jme3.scene.plugins.sdf.SdfSettings;
import com.jme3.scene.plugins.sdf.SurfaceAttributeBaker;
import com.jme3.scene.shape.Box;
import com.jme3.scene.shape.Quad;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.system.lwjgl.LwjglFrameTiming;
import com.jme3.system.lwjgl.LwjglWindow;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.TextureCubeMap;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import javax.imageio.ImageIO;

/**
 * TestSdfGi exercises diffuse transport, atlas scrolling and restoration.
 * Run {@code gradlew :jme3-examples:sdfGiVulkanSmoke -Psdfgi.cachedBounces=true
 * -Psdfgi.bounceCount=3} or use {@code sdfGiSmoke} for OpenGL.
 * Test unified sky SH with a constant radiance cubemap and a movable roof:
 * {@code gradlew :jme3-examples:sdfGiVulkanSmoke -PsdfgiRoof=true "-Psdfgi.unifiedSkySH=true"}.
 * Add {@code "-Psdfgi.matchSkyIntensity=true"} to test matching the separate
 * sky intensity in unified probes. Requires Vulkan compute or use sdfGiSmoke on OpenGL 4.3. The roof test is
 * automatic and needs no keyboard input. Explicitly setting unifiedSkySH=false restores
 * the original SH-only fixture with black specular faces.
 * Add {@code "-Psdfgi.openBoundary=true"} to the roof command to exercise
 * sky and sunlight at field exits. Omit it for conservative tracing.
 * <pre>{@code
 * // 第一步：在渲染线程启用环境光并提供就绪的天空立方体贴图。
 * settings.setReadSkyLight(true);
 * // 第二步：开启统一积分，比较遮盖、开口和关闭环境光三种状态。
 * settings.setUnifiedSkySH(true);
 * // 可选：按原天光强度写入探针。设为 false 恢复原统一积分。
 * settings.setMatchSkyIntensity(true);
 * // 室外可选：允许无遮挡射线从最外层距离场接收天光和平行光。
 * settings.setOpenBoundary(true);
 * gi.setSettings(settings);
 * // 第三步：在后续帧关闭统一积分，恢复原路径并等待重新收敛。
 * settings.setUnifiedSkySH(false);
 * settings.setOpenBoundary(false);
 * gi.setSettings(settings);
 * }</pre>
 * Use {@code sdfGiDemo} to inspect interactively. Omit the
 * property to restore path tracing without allocating feedback buffers.
 * <pre>{@code
 * // 第一步：在应用更新线程复制当前配置。
 * SDFGISettings before = state.getEffectiveSettings();
 * SDFGISettings cached = new SDFGISettings(before);
 * // 第二步：计算直接命中，后续反弹从上一批探针读取。静止几轮等待传播。
 * cached.setBounceCount(3);
 * cached.setCachedBounces(true);
 * state.setSettings(cached);
 * // 第三步：对照完成后释放缓存，恢复原有路径和参数。
 * state.setSettings(before);
 * }</pre>
 * Requires desktop OpenGL 4.3 or Vulkan with compute. Exercises both Forward
 * and deferred rendering, including transparent Lighting and PBRLighting.
 * Run {@code gradlew :jme3-examples:sdfGiDemo} or verify both backends with
 * {@code gradlew :jme3-examples:sdfGiSmoke :jme3-examples:sdfGiVulkanSmoke}.
 * The Vulkan task loads the same small room baked by the GL task. Press G to
 * toggle, V to cycle available debug modes, F to freeze and L to change the light.
 * The visibility cells (8) use a separate grid. GPU near fields add distance
 * cells (9). With near cards off, V also shows mesh albedo, normals and
 * emission (10-12). Magenta marks missing or rejected triangle owners.
 * P switches between Forward and TiledDeferredGPU. T toggles two unbaked
 * 50% alpha receivers. Both paths support depth-tested probe markers (5-7).
 * In voxel mode, leave mode 7 active while the moment atlas fills in batches.
 * Test GPU mesh LOD with the normal --verify run and JVM options
 * {@code -Dsdfgi.nearBudgetPolicy=Prioritize -Dsdfgi.voxelLodBias=1}.
 * <pre>{@code
 * // 第一步：默认只开启 GPU 近场，超预算时先降级再按优先级保留完整物体。
 * settings.setNearBudgetPolicy(SDFGISettings.NearBudgetPolicy.Prioritize);
 * // 第二步：在自动选择后再降一级，改回 0 仅取消额外偏移。
 * settings.setAutomaticVoxelLod(false); // 分批处理所有近场三角形。
 * settings.setVoxelLodBias(1);
 * settings.setAutomaticVoxelLod(true);
 * settings.setVoxelLodBias(0);
 * }</pre>
 * For isolated timing, pass --bench and optionally --gpu or --window.
 * For an unconfigured project, --project-off measures only one disabled stage.
 * The sdfGiBenchmark task takes -PsdfgiBackend=Vulkan, -PsdfgiWindow=true
 * and -Psdfgi.move=true for a moving camera. Use -Psdfgi.forward=true
 * to measure Forward instead of TiledDeferredGPU. With an SDL GL display,
 * -Psdfgi.phases=true also records final resolve and swap wall times.
 * Screen captures are only performed by --verify. With the default fixed
 * budget the built-in room also compares two live probe views 24 frames
 * apart before moving the camera or changing the light. Readback metrics use the
 * linear RGB8 channels. Add -PsdfgiWall=true to the sdfGiVulkanSmoke task
 * to check a lit emitter separated from a dark receiver by a thin partition.
 * Run {@code gradlew :jme3-examples:sdfGiVulkanSmoke -PsdfgiRoof=true}
 * after the GL room bake to compare vertical and oblique sunlight behind
 * a thin roof. This isolated GPU mesh check first uses sunlight alone,
 * then a constant diffuse sky with the sun disabled, with and without
 * the roof. The final phase disables both sources and checks for stale light.
 * // 第一步：用 sdfGiSmoke 生成房间。第二步：加 -PsdfgiRoof=true 测试顶板遮挡。
 * // 第三步：比较 roof-closed 和 roof-open 的间接光。
 * // 第四步：关掉平行光，比较 sky-covered、sky-open 和 sky-off。去掉参数恢复常规测试。
 * // 第五步：追加 -Psdfgi.useOcclusion=false 复测。此时反弹光沿表面扩大采样，
 * // 天光仍受屋顶遮挡。移除该参数恢复八角点可见性权重。
 * Verification uses RGBA16F and converts linear values to sRGB before
 * quantizing PNGs. The indirect-linear8 comparison simulates early rounding.
 * Use -Psdfgi.hdr=false for the original target. Test runtime fields with
 * {@code gradlew :jme3-examples:sdfGiVulkanSmoke -Psdfgi.width=1600 -Psdfgi.height=900
 * -Psdfgi.gpuDistanceField=true -Psdfgi.voxelOcclusion=true -Psdfgi.cells=true}.
 * Add -Psdfgi.sharedVoxelization=true to reuse the two near-field voxel grids
 * for visibility. The default uses separate passes. Run
 * {@code gradlew :jme3-examples:sdfGiVulkanClipmap} for full-volume comparisons.
 * Add -Psdfgi.unbaked=true to verify GPU near hits without bakes while
 * using mesh colors by default. Add -Psdfgi.surfaceCards=true to test
 * fallback with near cards enabled. This diagnostic pins its own
 * grid sizes so existing comparisons retain their original coverage.
 * Set -Psdfgi.visibilityGridSize=128 -Psdfgi.halfVisibility=true to resolve
 * a fine occupancy mask after coarse visibility propagation. Set
 * -Psdfgi.propagationCells=0 for full GPU distance propagation (default 6).
 * // 第一步：用 GPU 近场开启示例，默认从网格取材质，打开 surfaceCards 可优先使用卡片。
 * // 第二步：指定 visibilityGridSize=128，打开 halfVisibility 比较遮挡。
 * // 第三步：调节 updateFrames 与 convergenceFrames，设回 0 使用旧预算。
 * Add -Psdfgi.halfJumpFlood=true to try 64-cubed propagation with 128-cubed output.
 * With independent GPU fields, add -Psdfgi.gpuGridSize=128 -Psdfgi.minCellSize=0.125
 * to double the near resolution at the default one-unit probe spacing
 * while retaining the default span. Omit both to restore automatic 64-cubed fields.
 * The width, height, samples and warmup system properties use the sdfgi prefix.
 * Run the GL verification first to write the benchmark room. To load your own
 * baked J3O instead, set sdfgi.assets to the project asset root and sdfgi.model
 * to an asset-relative key. Keep the model's original runtime dependencies on
 * the classpath. Timing excludes scene baking. External --verify captures
 * bypass the imported world's post filters in memory so exposure history
 * cannot alter the texel comparisons. Benchmarks retain the project filters.
 * <pre>{@code
 * // 第一步：常规项目在 Render/project.properties 写入 sdfgi.enabled=true。
 * // 示例启动时在 GL 上生成小型测试资产，正式场景应提前在 SDK 完成两项烘焙。
 * SDFGIAppState state = stateManager.getState(SDFGIAppState.class);
 * // 第二步：调整每帧追踪量。网格滚动、八面体边框、距离矩历史由状态管理。
 * state.setMaxProbesPerFrame(256);
 * state.setRaysPerProbe(64);
 * // 可选：运行时选择近景 GPU 距离场、远景 CPU 异步合并和体素可见性。
 * SDFGISettings original = state.getEffectiveSettings();
 * SDFGISettings live = new SDFGISettings(original);
 * // 第三步：用默认预算优先更新视野内的新探针，前两次更新可借用粗级照明过渡。
 * live.setUpdateFrames(0);
 * live.setConvergenceFrames(0);
 * live.setHysteresis(0.9f); // 设为 0 关闭历史和粗级过渡，恢复 0.9 使用默认平滑。
 * live.setGpuDistanceField(true);
 * // 本地场景中，有烘焙卡片的物体优先使用卡片。新加入的无卡片网格使用自身材质。
 * live.setSurfaceCards(true);
 * live.setFarField(true);
 * live.setAsyncFarField(true);
 * live.setVoxelOcclusion(true);
 * live.setVisibilityGridSize(64);
 * live.setSharedVoxelization(true); // 默认关闭。两个近景网格共用精细朝向数据，额外占用 4 MiB。
 * live.setSdfShadows(true); // 接收面还要启用 Receive 或 CastAndReceive
 * state.setSettings(live);
 * state.setDebugMode(8); // 查看遮挡格子，切换 3 查看可见性
 * // 后续帧切换 9 查看两级 GPU 距离场。关闭近景卡片后用 10、11、12 查看网格属性。
 * state.setDebugMode(9);
 * // 独立网格可选 128 格，每格 0.125 个世界单位。旧配置默认 64 格，格长 0 表示自动。
 * live.setSharedVoxelization(false);
 * live.setGpuGridSize(128);
 * // 可选：先在 64³ 传播再精化到 128³。设回 false 恢复原来的全尺寸传播。
 * live.setHalfJumpFlood(true);
 * live.setPropagationCells(0); // 全网格传递最近表面的位置，恢复 6 可限制滚动开销
 * live.setVisibilityGridSize(128);
 * live.setHalfVisibility(true);
 * live.setUpdateFrames(16); // 每 16 帧更新一轮，0 恢复手动配额
 * live.setConvergenceFrames(30); // 0 恢复历史权重
 * live.setBounceCount(2); // 额外追踪一次漫反射，设回 0 使用低成本估计
 * live.setBounceFeedback(0.33f);
 * live.setMinCellSize(0.125f);
 * // 可选：每 8 个水平体素放置一个探针。设置 false 并重新应用可恢复手动间距。
 * live.setLinkProbeSpacing(true);
 * live.setSurfaceCards(false);
 * state.setSettings(live);
 * state.setDebugMode(10);
 * // 在后续帧恢复旧配置，所有修改均在应用线程上进行。
 * state.setSettings(original);
 * // 第三步：只看反弹光，随后恢复正常画面。
 * state.setDebugMode(1);
 * state.setDebugMode(0);
 * // 第四步：渲染线程切换到 Forward，共用当前网格。透明表面按自己的世界位置采样。
 * viewPort.setRenderPath(RenderPath.Forward);
 * state.setDebugMode(6); // 查看辐照度球，保持探针更新。下一帧或之后恢复模式 0。
 * state.setDebugMode(0);
 * Material pane = new Material(assetManager, "Common/MatDefs/Light/PBRLighting.j3md");
 * pane.setFloat("Metallic", 0f);
 * pane.setColor("BaseColor", new ColorRGBA(1f, 1f, 1f, 0.5f));
 * pane.getAdditionalRenderState().setBlendMode(RenderState.BlendMode.Alpha);
 * pane.getAdditionalRenderState().setDepthWrite(false);
 * Geometry panel = new Geometry("Pane", new Quad(2f, 2f));
 * panel.setMaterial(pane);
 * panel.setQueueBucket(RenderQueue.Bucket.Transparent);
 * rootNode.attachChild(panel);
 * // 第五步：切回延迟渲染，透明队列继续走 Forward。停用后恢复原有光照。
 * viewPort.setRenderPath(RenderPath.TiledDeferredGPU);
 * state.setEnabled(false);
 * state.setEnabled(true);
 * }</pre>
 */
public final class TestSdfGi extends SimpleApplication {
    private static final Path OUTPUT = Path.of("build", "sdfgi");
    private static final Path ROOM = OUTPUT.resolve("test-room.j3o");
    private final String model = System.getProperty("sdfgi.model");
    private final boolean partition = Boolean.getBoolean("sdfgi.wall");
    private final boolean roof = Boolean.getBoolean("sdfgi.roof");
    private final boolean hdr = Boolean.parseBoolean(System.getProperty("sdfgi.hdr", "true"));
    private FrameBuffer captureTarget;
    private ByteBuffer readback;
    private final String prefix = System.getProperty("sdfgi.prefix", "");
    private final Vector3f home = new Vector3f(0, 3.2f, 9.5f);
    private final boolean verify;
    private final boolean bench;
    private final boolean gpu;
    private final boolean vulkan;
    private final boolean window;
    private final boolean original;
    private final boolean projectOff;
    private final int warmup = Integer.getInteger("sdfgi.warmup", 250);
    private final int samples = Integer.getInteger("sdfgi.samples", 600);
    private final long[] times = new long[samples];
    private final long[] submit = new long[samples];
    private final boolean moving = Boolean.getBoolean("sdfgi.move");
    private final long[] swaps = new long[samples];
    private final long[] blits = new long[samples];
    private LwjglFrameTiming timing;
    private final DirectionalLight sun = new DirectionalLight();
    private EnvironmentLight testSky;
    private double coveredSky;
    private double openSky;
    private SDFGIAppState gi;
    private int frame;
    private int cacheWarmup;
    private int stage;
    private int[] queries;
    private long start;
    private long previous;
    private int[] off;
    private int[] on;
    private int[] indirect;
    private Node room;
    private Node panels;
    private int[] forwardCoverage;
    private int[] forwardLit;
    private int[] initialCells;
    private int[] liveProbes;

    private TestSdfGi(String[] args) {
        var flags = Arrays.asList(args);
        verify = flags.contains("--verify");
        bench = flags.contains("--bench");
        gpu = flags.contains("--gpu");
        vulkan = flags.contains("--vulkan");
        window = flags.contains("--window") || !verify && !bench;
        original = flags.contains("--original");
        projectOff = bench && flags.contains("--project-off");
        if (roof && (!verify || original || partition || model != null)) {
            throw new IllegalArgumentException("The roof check requires --verify with the built-in room");
        }
    }

    public static void main(String[] args) {
        TestSdfGi app = new TestSdfGi(args);
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(app.vulkan ? AppSettings.VULKAN_10 : AppSettings.LWJGL_OPENGL43);
        settings.setResolution(Integer.getInteger("sdfgi.width", app.verify ? 640 : 1600),
                Integer.getInteger("sdfgi.height", app.verify ? 360 : 900));
        settings.setAudioRenderer(null);
        settings.setFullscreen(Boolean.getBoolean("sdfgi.fullscreen"));
        settings.setVSync(false);
        settings.setSamples(0);
        settings.setFrameRate(-1);
        settings.setTitle("jME SDFGI | G toggle  V visualize  F freeze  L light");
        app.setSettings(settings);
        app.setShowSettings(false);
        app.setPauseOnLostFocus(false);
        app.start(app.window ? JmeContext.Type.Display : JmeContext.Type.OffscreenSurface);
    }

    private Geometry box(String name, float x, float y, float z, ColorRGBA color) {
        Geometry geometry = new Geometry(name, new Box(x, y, z));
        Material material = new Material(assetManager, "Common/MatDefs/Light/PBRLighting.j3md");
        material.setColor("BaseColor", color);
        if (name.equals("Emitter")) {
            material.setColor("Emissive", new ColorRGBA(1f, 0f, 0f, 1f));
            material.setFloat("EmissiveIntensity", 2f);
        }
        material.setFloat("Roughness", 0.9f);
        material.setFloat("Metallic", 0f);
        geometry.setMaterial(material);
        geometry.updateGeometricState();
        SdfGenerator.bake(geometry, new SdfSettings(32, 32, 32, 0.05f,
                SdfSettings.SignMode.UNSIGNED), null).attachTo(geometry);
        SurfaceAttributeBaker.bake(geometry, "sdfgi-room-1", renderManager, viewPort, 32, null)
                .attachTo(geometry);
        return geometry;
    }

    private void place(Geometry geometry, float x, float y, float z) {
        geometry.setLocalTranslation(x, y, z);
        room.attachChild(geometry);
    }

    private void togglePanels() {
        if (panels != null) {
            panels.removeFromParent();
            panels = null;
            return;
        }
        panels = new Node("Transparent receivers");
        for (int i = 0; i < 2; i++) {
            boolean pbr = i == 1;
            String modelName = pbr ? "PBRLighting" : "Lighting";
            Material material = new Material(assetManager, "Common/MatDefs/Light/" + modelName + ".j3md");
            if (pbr) {
                material.setFloat("Metallic", 0f);
            } else {
                material.setBoolean("UseMaterialColors", true);
            }
            material.setColor(pbr ? "BaseColor" : "Diffuse", new ColorRGBA(1f, 1f, 1f, 0.5f));
            material.getAdditionalRenderState().setBlendMode(RenderState.BlendMode.Alpha);
            material.getAdditionalRenderState().setDepthWrite(false);
            Geometry panel = new Geometry(modelName, new Quad(2f, 2f));
            panel.setLocalTranslation(pbr ? 0.3f : -2.3f, 1.5f, 3f);
            panel.setMaterial(material);
            panel.setQueueBucket(RenderQueue.Bucket.Transparent);
            panels.attachChild(panel);
        }
        rootNode.attachChild(panels);
    }

    private void loadRoom() throws IOException {
        if (partition) {
            loadPartition();
            return;
        }
        if (model != null) {
            Path assets = Path.of(System.getProperty("sdfgi.assets", "assets"));
            assetManager.registerLocator(assets.toString(), FileLocator.class);
            BinaryImporter importer = BinaryImporter.getInstance();
            importer.setAssetManager(assetManager);
            Spatial instance = (Spatial) importer.load(assets.resolve(model).toFile());
            WorldSettings world = instance.getControl(WorldSettings.class);
            if (verify && !original && world != null) {
                world.setPostProcessing(new FilterPostProcessor(assetManager), world.getEditorOptions());
            }
            room = new Node("External model");
            room.attachChild(instance);
            room.updateGeometricState();
            System.out.println("SDFGI_MODEL " + instance.getWorldBound() + " triangles=" + instance.getTriangleCount());
            home.set(9.5f, 2.1f, 0.05f);
            cam.setLocation(home.clone());
            cam.lookAtDirection(new Vector3f(-1f, 0.03f, 0f).normalizeLocal(), Vector3f.UNIT_Y);
        } else if (vulkan || bench) {
            BinaryImporter importer = BinaryImporter.getInstance();
            importer.setAssetManager(assetManager);
            room = (Node) importer.load(ROOM.toFile());
        } else {
            room = new Node("SDFGI Room");
            ColorRGBA neutral = new ColorRGBA(0.76f, 0.76f, 0.76f, 1f);
            place(box("Floor", 5f, 0.25f, 5f, neutral), 0, -0.25f, 0);
            place(box("Rear", 5f, 3f, 0.25f, neutral), 0, 3f, -5f);
            place(box("Red", 0.25f, 3f, 5f, new ColorRGBA(0.95f, 0.035f, 0.02f, 1)),
                    -5, 3, 0);
            place(box("Green", 0.25f, 3f, 5f, new ColorRGBA(0.04f, 0.8f, 0.08f, 1)),
                    5, 3, 0);
            place(box("Column", 0.9f, 1.7f, 1f, neutral), 1.6f, 1.7f, -1.4f);
            place(box("Block", 1.2f, 0.65f, 1.1f, neutral), -1.8f, 0.65f, 0.5f);
            if (verify) {
                Files.createDirectories(OUTPUT);
                BinaryExporter.getInstance().save(room, ROOM.toFile());
            }
        }
        if (roof) {
            // Halfway between samples on the 0.25-unit grid. Never save the lid.
            Geometry lid = new Geometry("Roof", new Box(5.5f, 0.01f, 5.5f));
            lid.setMaterial(((Geometry) room.getChild("Floor")).getMaterial());
            place(lid, 0f, 6.125f, 0f);
        }
        attachRoom();
        int blocks = Integer.getInteger("sdfgi.blocks", 0);
        if (blocks > 0) {
            Geometry sample = (Geometry) room.getChild("Block");
            int width = (int) Math.ceil(Math.sqrt(blocks));
            for (int i = 0; i < blocks; i++) {
                Geometry copy = sample.clone(false);
                copy.setLocalScale(3f / width, 0.3f + 0.15f * (i % 5), 3f / width);
                place(copy, ((i % width) + 0.5f) * 9f / width - 4.5f,
                        0.15f, ((i / width) + 0.5f) * 8f / width - 4f);
            }
        }
    }

    private void attachRoom() {
        if (Boolean.getBoolean("sdfgi.unbaked")) {
            room.depthFirstTraversal(spatial -> {
                spatial.setUserData(com.jme3.scene.plugins.sdf.SdfVolume.USER_DATA_KEY, null);
                spatial.setUserData(com.jme3.scene.plugins.sdf.SurfaceBakeData.USER_DATA_KEY, null);
            });
        }
        rootNode.attachChild(room);
    }

    private void loadPartition() throws IOException {
        // 第一步：用宽 0.16 的隔墙挡住左边的红色发光板。右侧不应收到红光。
        Path file = OUTPUT.resolve("thin-wall.j3o");
        if (vulkan) {
            BinaryImporter importer = BinaryImporter.getInstance();
            importer.setAssetManager(assetManager);
            room = (Node) importer.load(file.toFile());
        } else {
            room = new Node("Partition");
            place(box("Emitter", 0.1f, 4f, 2.5f, ColorRGBA.White), -2.4f, 0f, 1.5f);
            place(box("Divider", 0.08f, 5f, 5f, ColorRGBA.White), 0.35f, 0f, 0f);
            Files.createDirectories(OUTPUT);
            BinaryExporter.getInstance().save(room, file.toFile());
        }
        attachRoom();
        // 第二步：用不带烘焙数据的白色接收板隔离可见性误差。
        Geometry screen = new Geometry("Receiver", new Quad(8f, 4.5f));
        Material material = new Material(assetManager, "Common/MatDefs/Light/PBRLighting.j3md");
        material.setFloat("Metallic", 0f);
        screen.setMaterial(material);
        screen.setLocalTranslation(-3.65f, -2.25f, 0f);
        rootNode.attachChild(screen);
        cam.setParallelProjection(true);
        cam.setFrustum(0.1f, 20f, -4f, 4f, 2.25f, -2.25f);
        cam.setLocation(new Vector3f(0.35f, 0f, 6f));
        cam.lookAtDirection(new Vector3f(0f, 0f, -1f), Vector3f.UNIT_Y);
    }

    @Override
    public void simpleInitApp() {
        setDisplayFps(false);
        setDisplayStatView(false);
        viewPort.setBackgroundColor(new ColorRGBA(0.025f, 0.03f, 0.04f, 1));
        viewPort.setRenderPath(bench && Boolean.getBoolean("sdfgi.forward")
                ? RenderPath.Forward : RenderPath.TiledDeferredGPU);
        cam.setFrustumPerspective(52f, (float) cam.getWidth() / cam.getHeight(), 0.1f, 500f);
        cam.setLocation(home.clone());
        cam.lookAt(new Vector3f(0, 2f, -1.0f), Vector3f.UNIT_Y);
        flyCam.setEnabled(!bench && !verify);
        try {
            loadRoom();
        } catch (IOException error) {
            throw new IllegalStateException("Bake the room with the GL --verify run first", error);
        }
        sun.setDirection(roof ? new Vector3f(0f, -1f, 0f)
                : new Vector3f(-0.65f, -0.8f, -0.5f).normalizeLocal());
        sun.setColor(new ColorRGBA(2.6f, 2.6f, 2.6f, 1f));
        if (model != null) {
            sun.setDirection(new Vector3f(-0.25f, -1f, 0.15f).normalizeLocal());
            sun.setColor(new ColorRGBA(5f, 5f, 5f, 1f));
        }
        if (Boolean.getBoolean("sdfgi.sdfShadows")) {
            room.setShadowMode(com.jme3.renderer.queue.RenderQueue.ShadowMode.Receive);
        }
        if (!partition) {
            rootNode.addLight(sun);
        }
        if (!original && !projectOff) {
            setupGi();
        }
        if (verify && hdr) {
            // 第一步：用线性浮点目标保留暗部层次，不改变游戏窗口、曝光或后处理。
            captureTarget = new FrameBuffer(cam.getWidth(), cam.getHeight(), 1);
            captureTarget.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA16F));
            captureTarget.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.Depth));
            viewPort.setOutputFrameBuffer(captureTarget);
        }
        if (gpu) {
            queries = renderer.generateProfilingTasks(samples);
        }
        if (bench && window && Boolean.getBoolean("sdfgi.phases") && getContext() instanceof LwjglWindow) {
            LwjglWindow display = (LwjglWindow) getContext();
            if (display.isFrameTimingSupported()) {
                timing = new LwjglFrameTiming();
                display.setFrameTimingEnabled(true);
            }
        }
        if (!bench && !verify) {
            inputManager.addMapping("GI", new KeyTrigger(KeyInput.KEY_G));
            inputManager.addMapping("Debug", new KeyTrigger(KeyInput.KEY_V));
            inputManager.addMapping("Freeze", new KeyTrigger(KeyInput.KEY_F));
            inputManager.addMapping("Light", new KeyTrigger(KeyInput.KEY_L));
            inputManager.addMapping("Path", new KeyTrigger(KeyInput.KEY_P));
            inputManager.addMapping("Panels", new KeyTrigger(KeyInput.KEY_T));
            inputManager.addListener((ActionListener) (action, pressed, dt) -> {
                if (pressed) {
                    switch (action) {
                        case "GI":
                            gi.setEnabled(!gi.isEnabled());
                            break;
                        case "Debug":
                            SDFGISettings current = gi.getEffectiveSettings();
                            int last = !current.isGpuDistanceField() ? 8 : current.isSurfaceCards() ? 9 : 12;
                            gi.setDebugMode(gi.getDebugMode() >= last ? 0 : gi.getDebugMode() + 1);
                            break;
                        case "Freeze":
                            gi.setFrozen(!gi.isFrozen());
                            break;
                        case "Light":
                            sun.setEnabled(!sun.isEnabled());
                            break;
                        case "Path":
                            viewPort.setRenderPath(viewPort.getRenderPath() == RenderPath.Forward
                                    ? RenderPath.TiledDeferredGPU : RenderPath.Forward);
                            break;
                        case "Panels":
                            togglePanels();
                            break;
                        default:
                            break;
                    }
                }
            }, "GI", "Debug", "Freeze", "Light", "Path", "Panels");
        }
    }

    private void setupGi() {
        SDFGISettings settings = new SDFGISettings();
        settings.setEnabled(!verify && !bench);
        settings.setBaseProbeSpacing(Float.parseFloat(System.getProperty("sdfgi.spacing", "1.0")));
        settings.setLinkProbeSpacing(Boolean.getBoolean("sdfgi.linkProbeSpacing"));
        settings.setGpuGridSize(Integer.getInteger("sdfgi.gpuGridSize", 64));
        settings.setHalfJumpFlood(Boolean.getBoolean("sdfgi.halfJumpFlood"));
        settings.setVisibilityGridSize(Integer.getInteger("sdfgi.visibilityGridSize", 64));
        settings.setHalfVisibility(Boolean.parseBoolean(System.getProperty("sdfgi.halfVisibility", "false")));
        settings.setPropagationCells(Integer.getInteger("sdfgi.propagationCells", 6));
        settings.setUseOcclusion(Boolean.parseBoolean(System.getProperty("sdfgi.useOcclusion", "true")));
        settings.setReadSkyLight(Boolean.parseBoolean(System.getProperty("sdfgi.readSkyLight", "true")));
        settings.setBounceCount(Integer.getInteger("sdfgi.bounceCount", 0));
        settings.setCachedBounces(Boolean.getBoolean("sdfgi.cachedBounces"));
        settings.setMatchSkyIntensity(Boolean.getBoolean("sdfgi.matchSkyIntensity"));
        settings.setOpenBoundary(Boolean.getBoolean("sdfgi.openBoundary"));
        settings.setUnifiedSkySH(Boolean.parseBoolean(System.getProperty("sdfgi.unifiedSkySH", "true")));
        settings.setBounceFeedback(Float.parseFloat(System.getProperty("sdfgi.bounceFeedback", "1")));
        settings.setProbeBias(Float.parseFloat(System.getProperty("sdfgi.probeBias", "0")));
        settings.setYScale(Float.parseFloat(System.getProperty("sdfgi.yScale", "1")));
        settings.setUpdateFrames(Integer.getInteger("sdfgi.updateFrames", 0));
        settings.setConvergenceFrames(Integer.getInteger("sdfgi.convergenceFrames", 0));
        settings.setMinCellSize(Float.parseFloat(System.getProperty("sdfgi.minCellSize", "0")));
        settings.setProbeCascades(Integer.getInteger("sdfgi.cascades", settings.getProbeCascades()));
        settings.setMaxProbesPerFrame(Integer.getInteger("sdfgi.probes", 256));
        settings.setRaysPerProbe(Integer.getInteger("sdfgi.rays", 64));
        settings.setGpuTargetMs(Float.parseFloat(System.getProperty("sdfgi.gpuTargetMs", "0")));
        settings.setHalfResolution(Boolean.getBoolean("sdfgi.half"));
        settings.setGpuDistanceField(Boolean.getBoolean("sdfgi.gpuDistanceField"));
        settings.setSurfaceCards(Boolean.getBoolean("sdfgi.surfaceCards"));
        settings.setFarField(Boolean.getBoolean("sdfgi.farField"));
        settings.setNearBudgetPolicy(SDFGISettings.NearBudgetPolicy.valueOf(
                System.getProperty("sdfgi.nearBudgetPolicy", "Prioritize")));
        settings.setAutomaticVoxelLod(Boolean.parseBoolean(System.getProperty("sdfgi.automaticVoxelLod", "true")));
        settings.setVoxelLodBias(Integer.getInteger("sdfgi.voxelLodBias", 0));
        settings.setAsyncFarField(Boolean.getBoolean("sdfgi.asyncFarField"));
        settings.setVoxelOcclusion(Boolean.getBoolean("sdfgi.voxelOcclusion"));
        settings.setSharedVoxelization(Boolean.getBoolean("sdfgi.sharedVoxelization"));
        settings.setSdfShadows(Boolean.getBoolean("sdfgi.sdfShadows"));
        if (roof) {
            settings.setGpuDistanceField(true);
            settings.setGpuGridSize(128);
            settings.setMinCellSize(0.25f);
            settings.setSurfaceCards(false);
            settings.setReadSkyLight(true);
            settings.setVoxelOcclusion(true);
            settings.setSharedVoxelization(false);
        }
        if (verify && !partition && !roof && model == null && settings.isCachedBounces()
                && settings.getMaxProbesPerFrame() >= 256 && settings.getGpuTargetMs() == 0f
                && settings.getBounceCount() != 1 && settings.getBounceFeedback() > 0f) {
            // Compare identical live frames only after each order has had
            // both ray phases and the slowest cascade has propagated.
            int orders = Math.max(1, settings.getBounceCount() - 1);
            int cycle = ((1 << settings.getProbeCascades()) - 1) * 4096;
            cacheWarmup = (2 * orders + 5) * cycle / settings.getMaxProbesPerFrame();
        }
        gi = stateManager.getState(SDFGIAppState.class);
        if (gi == null) {
            gi = new SDFGIAppState(rootNode, viewPort, settings);
            stateManager.attach(gi);
        } else {
            gi.setSettings(settings);
        }
    }

    @Override
    public void simpleUpdate(float tpf) {
        if ((partition || roof) && verify) {
            if (roof && frame == 221) {
                sun.setDirection(new Vector3f(-0.5f, -0.5f, -1f).normalizeLocal());
            } else if (roof && frame == 451) {
                sun.setEnabled(false);
                // Unified integration reads directional radiance. Match the
                // unit SH polynomial with white faces only in that test.
                boolean unified = gi.getEffectiveSettings().isUnifiedSkySH();
                testSky = new EnvironmentLight();
                Vector3f[] coefficients = new Vector3f[9];
                for (int i = 0; i < coefficients.length; i++) {
                    coefficients[i] = new Vector3f();
                }
                coefficients[0].set(1f, 1f, 1f);
                ArrayList<ByteBuffer> faces = new ArrayList<>();
                for (int face = 0; face < 6; face++) {
                    ByteBuffer texel = BufferUtils.createByteBuffer(4);
                    if (unified) {
                        texel.putInt(0, -1);
                    }
                    faces.add(texel);
                }
                Image skyImage = new Image(Image.Format.RGBA8, 1, 1, 0, faces, ColorSpace.Linear);
                TextureCubeMap specular = new TextureCubeMap(skyImage);
                specular.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
                testSky.setPrefilteredMap(specular);
                testSky.setNbMipMaps(1);
                testSky.setShCoeffs(coefficients);
                testSky.setDiffuseEnabled(true);
                testSky.setIntensity(0.25f);
                testSky.setReady(true);
                rootNode.addLight(testSky);
            } else if (roof && frame == 681) {
                room.detachChildNamed("Roof");
            } else if (roof && frame == 911) {
                testSky.setEnabled(false);
            }
            gi.setEnabled(true);
            gi.setDebugMode(1);
            return;
        }
        if (verify && !original) {
            switch (frame) {
                case 4:
                    gi.setEnabled(true);
                    break;
                case 132:
                    if (model == null && gi.getEffectiveSettings().getMaxProbesPerFrame() >= 256
                            && gi.getEffectiveSettings().getGpuTargetMs() == 0f) {
                        gi.setDebugMode(6);
                    }
                    break;
                case 160:
                    gi.setDebugMode(0);
                    break;
                case 161:
                    if (Boolean.getBoolean("sdfgi.cells")) {
                        gi.setDebugMode(8);
                    }
                    break;
                case 163:
                    gi.setDebugMode(0);
                    break;
                case 165:
                    gi.setDebugMode(1);
                    break;
                case 167:
                    gi.setDebugMode(2);
                    break;
                case 169:
                    gi.setDebugMode(3);
                    break;
                case 171:
                    gi.setDebugMode(4);
                    break;
                case 173:
                case 174:
                case 175:
                    gi.setDebugMode(frame - 168);
                    break;
                case 176:
                    gi.setDebugMode(1);
                    sun.setEnabled(false);
                    break;
                case 320:
                    sun.setEnabled(true);
                    gi.setDebugMode(0);
                    cam.setLocation(cam.getLocation().add(2048, 0, -2048));
                    break;
                case 323:
                    cam.setLocation(home.clone());
                    break;
                case 516:
                    if (Boolean.getBoolean("sdfgi.cells")) {
                        gi.setDebugMode(8);
                        cam.setLocation(home.add(0, 0, 4));
                    }
                    break;
                case 518:
                    if (Boolean.getBoolean("sdfgi.cells")) {
                        cam.setLocation(home.clone());
                    }
                    break;
                case 520:
                    gi.setDebugMode(0);
                    break;
                case 545:
                    if (model == null) {
                        gi.setFrozen(true);
                        viewPort.setRenderPath(RenderPath.Forward);
                    }
                    break;
                case 548:
                    if (model == null) {
                        // Keep the six traced walls but isolate the alpha response over black.
                        room.setCullHint(Spatial.CullHint.Always);
                        viewPort.setBackgroundColor(ColorRGBA.Black);
                        togglePanels();
                        gi.setDebugMode(1);
                    }
                    break;
                case 551:
                    if (model == null) {
                        gi.setDebugMode(4);
                    }
                    break;
                case 554:
                    if (model == null) {
                        viewPort.setRenderPath(RenderPath.TiledDeferredGPU);
                    }
                    break;
                case 557:
                    if (model == null) {
                        togglePanels();
                        room.setCullHint(Spatial.CullHint.Inherit);
                        viewPort.setBackgroundColor(new ColorRGBA(0.025f, 0.03f, 0.04f, 1));
                        viewPort.setRenderPath(RenderPath.Forward);
                        gi.setDebugMode(5);
                    }
                    break;
                case 560:
                case 563:
                    if (model == null) {
                        gi.setDebugMode(frame == 560 ? 6 : 7);
                    }
                    break;
                case 616:
                    if (model == null) {
                        gi.setDebugMode(0);
                        viewPort.setRenderPath(RenderPath.TiledDeferredGPU);
                        gi.setFrozen(false);
                    }
                    gi.setEnabled(false);
                    break;
                default:
                    break;
            }
        }
        if (bench) {
            if (moving) {
                float travel = (float) Math.sin(frame * Math.PI / 300.0);
                cam.setLocation(home.add(model == null ? 3f * travel : -6f * travel, 0f, 0f));
            }
            if (frame == 0 && !original && !projectOff) {
                gi.setEnabled(stage == 1 || stage == 2);
            }
            if (frame >= warmup && frame < warmup + samples) {
                int sample = frame - warmup;
                if (timing != null && ((LwjglWindow) getContext()).copyFrameTiming(timing)) {
                    blits[sample] = timing.getDurationNanos(LwjglFrameTiming.Phase.FINAL_RESOLVE_BLIT);
                    swaps[sample] = timing.getDurationNanos(LwjglFrameTiming.Phase.SWAP);
                }
                if (gpu) {
                    renderer.startProfiling(queries[sample]);
                }
                start = System.nanoTime();
                times[sample] = start - previous;
            }
            previous = System.nanoTime();
        }
    }

    @Override
    public void simpleRender(RenderManager rm) {
        if (verify && original && frame == 3) {
            capture("original");
            stop();
        } else if (verify && !original) {
            check();
        }
        if (bench) {
            int sample = frame - warmup;
            if (sample >= 0 && sample < samples) {
                submit[sample] = System.nanoTime() - start;
                if (gpu) {
                    renderer.stopProfiling();
                }
            }
            if (sample >= samples && (!gpu || renderer.isTaskResultAvailable(queries[samples - 1]))) {
                report();
                frame = -1;
                stage++;
                if (original || projectOff || stage == 4) {
                    if (gpu) {
                        renderer.deleteProfilingTasks(queries);
                    }
                    stop();
                }
            }
        }
        if (frame == 131 && cacheWarmup > 0) {
            cacheWarmup--;
            return;
        }
        frame++;
    }

    private void report() {
        if (gpu) {
            for (int i = 0; i < samples; i++) {
                times[i] = renderer.getProfilingTime(queries[i]);
            }
        }
        Arrays.sort(times);
        Arrays.sort(submit);
        if (timing != null) {
            Arrays.sort(swaps);
            Arrays.sort(blits);
            System.out.printf(java.util.Locale.ROOT,
                    "SDFGI_DISPLAY stage=%d blit=%.4f swap=%.4f%n", stage,
                    blits[samples / 2] / 1e6, swaps[samples / 2] / 1e6);
        }
        String mode = original ? "original" : projectOff ? "projectOff" : gi.isEnabled() ? "on" : "off";
        double fps = window && !gpu ? 1e9 * samples / Arrays.stream(times).sum() : 0;
        System.out.printf(java.util.Locale.ROOT,
                "SDFGI_BENCH %s %dx%d %s stage=%d %s median=%.4f p95=%.4f p99=%.4f submit=%.4f displayFPS=%.2f %s%n",
                vulkan ? "VK" : "GL", cam.getWidth(), cam.getHeight(), mode, stage, gpu ? "GPU" : "wall",
                times[samples / 2] / 1e6, times[samples * 95 / 100] / 1e6, times[samples * 99 / 100] / 1e6,
                submit[samples / 2] / 1e6, fps, gi == null ? "" : gi.getStatus());
    }

    private int[] capture(String label) {
        int width = cam.getWidth();
        int height = cam.getHeight();
        if (readback == null) {
            readback = BufferUtils.createByteBuffer(width * height * (hdr ? 16 : 4));
        }
        renderer.readFrameBufferWithFormat(viewPort.getOutputFrameBuffer(), readback.clear(),
                hdr ? Image.Format.RGBA32F : Image.Format.RGBA8);
        BufferedImage output = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        BufferedImage quantized = hdr && "indirect".equals(label)
                ? new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB) : null;
        int[] rgb = new int[width * height * 3];
        // 第二步：同一帧模拟线性 8 位截断，并与直接从浮点转 sRGB 的结果比较。
        // Existing numerical acceptance checks stay in linear RGB8 for both paths.
        int[] encoded = new int[65536];
        for (int i = 0; i < encoded.length; i++) {
            double x = i / 65535.0;
            encoded[i] = (int) Math.round(255 * (x <= 0.0031308
                    ? x * 12.92 : 1.055 * Math.pow(x, 1.0 / 2.4) - 0.055));
        }
        for (int i = 0; i < width * height; i++) {
            int display = 0;
            int reference = 0;
            for (int c = 0; c < 3; c++) {
                int index = i * 4 + c;
                float linear = hdr ? readback.getFloat(index * 4) : (readback.get(index) & 255) / 255f;
                if (!Float.isFinite(linear)) {
                    throw new AssertionError("Invalid HDR pixel in " + label);
                }
                linear = Math.max(0f, Math.min(1f, linear));
                int code = Math.round(255f * linear);
                rgb[i * 3 + c] = code;
                display = (display << 8) | encoded[Math.round(65535f * linear)];
                reference = (reference << 8) | encoded[code * 257];
            }
            output.setRGB(i % width, height - i / width - 1, display);
            if (quantized != null) {
                quantized.setRGB(i % width, height - i / width - 1, reference);
            }
        }
        try {
            Files.createDirectories(OUTPUT);
            String name = prefix + (vulkan ? "vk-" : "gl-") + label;
            ImageIO.write(output, "png", OUTPUT.resolve(name + ".png").toFile());
            if (quantized != null) {
                ImageIO.write(quantized, "png", OUTPUT.resolve(name + "-linear8.png").toFile());
            }
        } catch (IOException error) {
            throw new IllegalStateException(error);
        }
        System.out.println("SDFGI_IMAGE " + label + " hash=" + Arrays.hashCode(rgb)
                + (original ? "" : " " + gi.getStatus()));
        return rgb;
    }

    @Override
    public void destroy() {
        if (captureTarget != null) {
            viewPort.setOutputFrameBuffer(null);
            captureTarget.dispose();
        }
        super.destroy();
    }

    private static double difference(int[] a, int[] b) {
        long sum = 0;
        for (int i = 0; i < a.length; i++) {
            sum += Math.abs(a[i] - b[i]);
        }
        return sum / (double) a.length;
    }

    private void checkBounce(int[] dark) {
        int width = cam.getWidth();
        int height = cam.getHeight();
        long red = 0;
        long green = 0;
        long residual = 0;
        int count = 0;
        // The floor is neutral. It can only pick up red here via the left wall.
        for (int y = height / 8; y < height / 6; y++) {
            for (int x = width / 6; x < width / 4; x++) {
                int p = 3 * (x + y * width);
                red += indirect[p];
                green += indirect[p + 1];
                residual += dark[p] + dark[p + 1] + dark[p + 2];
                count++;
            }
        }
        System.out.printf(java.util.Locale.ROOT,
                "SDFGI_BOUNCE red=%.3f green=%.3f residual=%.3f%n",
                red / (double) count, green / (double) count, residual / (3.0 * count));
        if (red <= green + count || residual > count * 3L) {
            throw new AssertionError("Missing color transfer or stale lighting after lamp change");
        }
    }

    private void check() {
        if (roof) {
            if (frame == 220) {
                indirect = capture("roof-closed");
            } else if (frame == 450) {
                int[] open = capture("roof-open");
                double dark = partitionBand(indirect, -1) + partitionBand(indirect, 1);
                double bright = partitionBand(open, -1) + partitionBand(open, 1);
                System.out.printf(java.util.Locale.ROOT,
                        "SDFGI_ROOF vertical=%.4f oblique=%.4f%n", dark, bright);
                if (bright < 2.0 || dark > 0.1 * bright) {
                    throw new AssertionError("Sunlight leaked through the roof or failed to enter the doorway");
                }
            } else if (frame == 680) {
                coveredSky = partitionBand(capture("sky-covered"), -1);
            } else if (frame == 910) {
                openSky = partitionBand(capture("sky-open"), -1);
            } else if (frame == 1140) {
                double offSky = partitionBand(capture("sky-off"), -1);
                System.out.printf(java.util.Locale.ROOT,
                        "SDFGI_SKY covered=%.4f open=%.4f off=%.4f%n", coveredSky, openSky, offSky);
                if (coveredSky < 0.5 || openSky < coveredSky * 1.25 || offSky > 0.5) {
                    throw new AssertionError("Missing or unoccluded sky, or stale light after disabling the sky");
                }
                stop();
            }
            return;
        }
        if (partition) {
            if (frame == 220) {
                int[] rgb = capture("partition");
                double bright = partitionBand(rgb, -1);
                double dark = partitionBand(rgb, 1);
                System.out.printf(java.util.Locale.ROOT,
                        "SDFGI_PARTITION bright=%.4f dark=%.4f%n", bright, dark);
                if (bright < 8.0 || dark > 0.03 * bright) {
                    throw new AssertionError("Too little light or excessive leakage across the partition");
                }
                stop();
            }
            return;
        }
        switch (frame) {
            case 3:
                off = capture("off");
                break;
            case 134:
                if (gi.getDebugMode() == 6) {
                    liveProbes = capture("live-probes");
                }
                break;
            case 158:
                if (liveProbes != null) {
                    int[] next = capture("live-probes-later");
                    if (gi.isFrozen() || gi.getLastProbeCount() <= 0 || !Arrays.equals(liveProbes, next)) {
                        throw new AssertionError("Static probe lighting changed or stopped updating");
                    }
                    liveProbes = null;
                }
                break;
            case 164:
                on = capture("on");
                break;
            case 162:
                if (Boolean.getBoolean("sdfgi.cells")) {
                    initialCells = capture("cells");
                }
                break;
            case 166:
                indirect = capture("indirect");
                break;
            case 168:
                capture("cascades");
                break;
            case 170:
                capture("visibility");
                break;
            case 172:
                capture("coverage");
                break;
            case 173:
                capture("relocation");
                break;
            case 174:
                capture("probes");
                break;
            case 175:
                capture("moments");
                break;
            case 319:
                int[] dark = capture("dark");
                System.out.println("SDFGI_DELTA on=" + difference(on, off) + " lamp=" + difference(indirect, dark));
                if (difference(on, off) < 0.1 || difference(indirect, dark) < 0.1) {
                    throw new AssertionError("No visible dynamic indirect light");
                }
                if (model == null && Integer.getInteger("sdfgi.blocks", 0) == 0) {
                    checkBounce(dark);
                }
                break;
            case 519:
                if (initialCells != null && !Arrays.equals(initialCells, capture("cells-return"))) {
                    throw new AssertionError("Voxel scroll or teleport left stale cells");
                }
                initialCells = null;
                break;
            case 322:
                capture("teleport");
                if (model == null && viewPort.getSdfGiLighting() != null) {
                    throw new AssertionError("Teleported camera still has the room's lighting");
                }
                break;
            case 544:
                int[] restored = capture("return");
                if (difference(restored, off) < 0.1) {
                    throw new AssertionError("No indirect light after returning");
                }
                break;
            case 547:
                if (model == null) {
                    forwardLit = capture("forward");
                    if (difference(forwardLit, off) < 0.1) {
                        throw new AssertionError("Forward dropped the rolling probe field");
                    }
                }
                break;
            case 550:
                if (model == null) {
                    int[] bounce = capture("forward-alpha-indirect");
                    int width = cam.getWidth();
                    int height = cam.getHeight();
                    for (int sign : new int[]{-1, 1}) {
                        int x = width / 2 + sign * height / 5;
                        int pixel = 3 * (height / 2 * width + x);
                        if (bounce[pixel] + bounce[pixel + 1] + bounce[pixel + 2] == 0) {
                            throw new AssertionError("Missing transparent indirect light at x=" + x);
                        }
                    }
                }
                break;
            case 553:
                if (model == null) {
                    forwardCoverage = capture("forward-alpha");
                    checkTransparentCoverage(forwardCoverage);
                }
                break;
            case 556:
                if (model == null) {
                    int[] mixed = capture("deferred-alpha");
                    checkTransparentCoverage(mixed);
                    if (!Arrays.equals(mixed, forwardCoverage)) {
                        throw new AssertionError("Alpha response changed when switching pipelines");
                    }
                }
                break;
            case 559:
            case 562:
            case 615:
                if (model == null) {
                    String label = frame == 559 ? "positions" : frame == 562 ? "irradiance" : "moments";
                    if (difference(capture("forward-" + label), forwardLit) < 0.1) {
                        throw new AssertionError("Missing Forward probe overlay: " + label);
                    }
                }
                break;
            case 618:
                int[] disabled = capture("disabled");
                if (!Arrays.equals(disabled, off) || viewPort.getSdfGiLighting() != null) {
                    throw new AssertionError("SDFGI remained active after disabling");
                }
                System.out.println("SDFGI_PASS restore=" + difference(disabled, off));
                stop();
                break;
            default:
                break;
        }
    }

    // 第三步：沿隔墙两侧对称取样，比较同一接收面上的线性红色通道。
    private double partitionBand(int[] rgb, int side) {
        int width = cam.getWidth();
        int height = cam.getHeight();
        int count = 0;
        long sum = 0;
        for (int y = height / 3; y < 2 * height / 3; y++) {
            for (int i = width / 50; i < width / 9; i++) {
                int x = width / 2 + i * side;
                sum += rgb[3 * (x + y * width)];
                count++;
            }
        }
        return sum / (double) count;
    }

    private void checkTransparentCoverage(int[] rgb) {
        // Full coverage is white. Blending a single 50% layer over black must
        // preserve half the energy on both sides of the optical axis.
        int width = cam.getWidth();
        int height = cam.getHeight();
        for (int sign : new int[]{-1, 1}) {
            int x = width / 2 + sign * height / 5;
            int pixel = 3 * (height / 2 * width + x);
            for (int channel = 0; channel < 3; channel++) {
                int value = rgb[pixel + channel];
                if (Math.abs(value - 128) > 2) {
                    throw new AssertionError("Expected 50% coverage at x=" + x + ", got " + value);
                }
            }
        }
    }

    @Override
    public void handleError(String message, Throwable error) {
        if (verify || bench) {
            error.printStackTrace();
            System.exit(1);
        }
        super.handleError(message, error);
    }
}
