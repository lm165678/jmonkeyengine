package jme3test.sdf;

import com.jme3.app.SimpleApplication;
import com.jme3.app.state.AppState;
import com.jme3.asset.DesktopAssetManager;
import com.jme3.asset.plugins.FileLocator;
import com.jme3.math.Vector3f;
import com.jme3.post.FilterPostProcessor;
import com.jme3.post.WorldSettings;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.RenderPath;
import com.jme3.scene.Spatial;
import com.jme3.scene.plugins.sdf.SDFGIAppState;
import com.jme3.scene.plugins.sdf.SDFGISettings;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.system.Timer;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.util.BufferUtils;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import javax.imageio.ImageIO;

/**
 * Offscreen SDFGI replay of a project's J3O at a fixed 60 Hz simulation step.
 * Requires desktop OpenGL 4.3 or Vulkan compute, jme3-plugins including its
 * project provider, and the scene's original asset and runtime dependencies.
 * Automated verification from the repository root (no interactive controls):
 * <pre>{@code
 * gradlew :jme3-examples:sdfGiSceneReplay -Psdfgi.vulkan=true -Psdfgi.assets=../TestGame/assets -Psdfgi.model=Scenes/TestSDFGI2.j3o -Psdfgi.near=3.4576,5.5833,2.8036 -Psdfgi.dir=0.9802,-0.0517,0.1912 -Psdfgi.far=-6.1,5.5833,2.8036 -Psdfgi.spacing=1 -Psdfgi.voxelOcclusion=true
 * }</pre>
 * For five matching GPU and probe rings append these options to the command above:
 * <pre>{@code
 * -Psdfgi.gpuDistanceField=true -Psdfgi.probeCascades=5 -Psdfgi.linkDistanceFieldCascades=true -Psdfgi.linkProbeSpacing=true -Psdfgi.minCellSize=0.2
 * }</pre>
 * Set linkDistanceFieldCascades=false to restore the manual gpuDistanceFieldCascades
 * count (default 2). The saved project and scene are never rewritten.
 * Append -Psdfgi.automaticTraceSteps=true for per-ray traversal limits.
 * False restores a single manual limit across all GPU levels (default 32).
 * Use -Psdfgi.openBoundary=true for sky on budget exhaustion in open scenes.
 * To compare the optional spatial transition, run the same camera path
 * twice with the following overrides, changing only the final flag to false
 * on the second run. Both runs keep the existing motion fade.
 * <pre>{@code
 * -Psdfgi.gpuDistanceField=true -Psdfgi.sharedVoxelization=false -Psdfgi.farField=false -Psdfgi.openBoundary=true -Psdfgi.smoothDistanceTransition=true
 * }</pre>
 * The default is TiledDeferredGPU with the saved exposure and post filters.
 * Add -Psdfgi.unifiedSkySH=true to integrate sky radiance into diffuse probes,
 * false for separate sky shading, or omit it to inherit the scene and project.
 * Add -Psdfgi.matchSkyIntensity=true to match separate sky intensity in unified probes.
 * Use -Psdfgi.raw=true to bypass filters, -Psdfgi.forward=true for Forward,
 * or -Psdfgi.voxelOcclusion=false for moments. Direct Java execution accepts
 * the same system properties (-D) and --raw, --forward, --vulkan, --voxel or
 * --moments. For scenes saved with Minie, supply the matching Minie, Heart,
 * sim-math and platform jars as a single -Psdfgi.minieClasspath argument
 * (separate paths with File.pathSeparator). This replaces jme3-jbullet for
 * replay only. Use -Psdfgi.nativeLibrary=path/to/bulletjme.dll to load a
 * native dependency before deserialization. For preinstalled LWJGL binaries
 * use -Psdfgi.nativeDir=path/to/natives to skip automatic extraction.
 * Default settle/travel counts are 192/96 frames.
 * Each run writes a fresh directory under build/sdfgi-replay. Drift is measured
 * in sRGB8 codes at identical poses. Readbacks make this unsuitable for timing.
 * Optionally use -Psdfgi.wallCheck=x,y,width,height on a continuous, lit,
 * untextured wall at the near pose (top-left pixel coordinates). Both settled
 * captures must have a median row minimum above black and a median largest
 * horizontal step of at most 16 luma codes. Omit the option for general scenes.
 * <pre>{@code
 * // 第一步：启动前注册项目的 assets，自动读取 Render/project.properties。
 * // 第二步：加载 J3O，仅在内存中开启 SDFGI，未指定的参数继承场景和项目。
 * Properties overrides = world.getSdfGiOverrides();
 * overrides.setProperty("sdfgi.enabled", "true");
 * // 第三步，固定首级体素和间距，按探针级数扩展 GPU 距离场。
 * overrides.setProperty("sdfgi.gpuDistanceField", "true");
 * overrides.setProperty("sdfgi.probeCascades", "5");
 * overrides.setProperty("sdfgi.linkDistanceFieldCascades", "true");
 * overrides.setProperty("sdfgi.linkProbeSpacing", "true");
 * overrides.setProperty("sdfgi.minCellSize", "0.2");
 * // 在应用线程启用按距离计算步数，设为 false 恢复手动值。天光回退独立设置。
 * overrides.setProperty("sdfgi.automaticTraceSteps", "true");
 * // 可选：在开放场景中启用连续距离混合。设为 false 恢复原采样，移动渐变不变。
 * overrides.setProperty("sdfgi.sharedVoxelization", "false");
 * overrides.setProperty("sdfgi.farField", "false");
 * overrides.setProperty("sdfgi.openBoundary", "true");
 * overrides.setProperty("sdfgi.smoothDistanceTransition", "true");
 * world.setSdfGiOverrides(overrides);
 * // 第四步：应用线程挂载场景，按相同路线往返，比较中点与返回原位的画面。
 * rootNode.attachChild(scene);
 * // 第五步，结束时自动释放视口，重启并省略覆盖参数即可恢复原设置。
 * // 可选：在起点截图中选一块不含物体轮廓的受光平墙，检查往返后的黑块和竖带。
 * // 例如 1600×900 截图中用 -Psdfgi.wallCheck=948,270,112,295 指定矩形。
 * }</pre>
 */
public final class TestSdfGiSceneReplay extends SimpleApplication {
    private final Vector3f near = vector("near", "3.4576,5.5833,2.8036");
    private final Vector3f far = vector("far", "-6.1,5.5833,2.8036");
    private final Vector3f direction = vector("dir", "0.9802,-0.0517,0.1912").normalizeLocal();
    private final Vector3f position = new Vector3f();
    private final int settle = Integer.getInteger("sdfgi.settle", 192);
    private final int travel = Integer.getInteger("sdfgi.travel", 96);
    private final int[] srgb = new int[65536];
    private final List<String> flags;
    private final Path output;
    private FrameBuffer target;
    private ByteBuffer pixels;
    private int frame;
    private int[] home;
    private int[] midpoint;
    private int[] arrival;

    private TestSdfGiSceneReplay(String[] args) throws IOException {
        super(new AppState[0]);
        flags = Arrays.asList(args);
        if (settle < 2 || travel < 2 || direction.cross(Vector3f.UNIT_Y).lengthSquared() < 1e-8f) {
            throw new IllegalArgumentException("Need settle and travel >= 2 and a direction distinct from Y");
        }
        Path assets = Path.of(required("assets")).toRealPath();
        Path folder = Path.of("build", "sdfgi-replay").toAbsolutePath().normalize();
        if (folder.startsWith(assets)) {
            throw new IllegalArgumentException("Replay output cannot lie inside the asset root");
        }
        output = Files.createTempDirectory(Files.createDirectories(folder), "run-");
        DesktopAssetManager manager = new DesktopAssetManager(true);
        manager.registerLocator(assets.toString(), FileLocator.class);
        setAssetManager(manager);
        for (int i = 0; i < srgb.length; i++) {
            double x = i / 65535.0;
            srgb[i] = (int) Math.round(255 * (x <= 0.0031308
                    ? 12.92 * x : 1.055 * Math.pow(x, 1.0 / 2.4) - 0.055));
        }
    }

    private static String required(String key) {
        String value = System.getProperty("sdfgi." + key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing sdfgi." + key);
        }
        return value;
    }

    private static Vector3f vector(String key, String fallback) {
        String[] parts = System.getProperty("sdfgi." + key, fallback).split(",");
        if (parts.length != 3) {
            throw new IllegalArgumentException("Expected x,y,z for sdfgi." + key);
        }
        Vector3f value = new Vector3f(Float.parseFloat(parts[0]), Float.parseFloat(parts[1]),
                Float.parseFloat(parts[2]));
        if (!Vector3f.isValidVector(value)) {
            throw new IllegalArgumentException("Non-finite sdfgi." + key);
        }
        return value;
    }

    private boolean option(String key) {
        return flags.contains("--" + key) || Boolean.getBoolean("sdfgi." + key);
    }

    public static void main(String[] args) throws IOException {
        String library = System.getProperty("sdfgi.nativeLibrary");
        if (library != null) {
            System.load(Path.of(library).toAbsolutePath().toString());
        }
        TestSdfGiSceneReplay app = new TestSdfGiSceneReplay(args);
        AppSettings config = new AppSettings(true);
        config.setRenderer(app.option("vulkan") ? AppSettings.VULKAN_10 : AppSettings.LWJGL_OPENGL43);
        config.setResolution(Integer.getInteger("sdfgi.width", 1600), Integer.getInteger("sdfgi.height", 900));
        config.setSamples(0);
        config.setAudioRenderer(null);
        config.setUseInput(false);
        config.setGammaCorrection(false);
        config.setVSync(false);
        config.setFrameRate(-1);
        app.setSettings(config);
        app.setShowSettings(false);
        app.setPauseOnLostFocus(false);
        app.setTimer(new FixedTimer());
        app.start(JmeContext.Type.OffscreenSurface);
    }

    @Override
    public void simpleInitApp() {
        getSceneServices().setStartCameraEnabled(false);
        viewPort.setRenderPath(option("forward") ? RenderPath.Forward : RenderPath.TiledDeferredGPU);
        int width = cam.getWidth();
        int height = cam.getHeight();
        cam.setFrustumPerspective(45f, (float) width / height, 0.01f, 500f);
        target = new FrameBuffer(width, height, 1);
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA16F));
        target.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.Depth));
        viewPort.setOutputFrameBuffer(target);
        pixels = BufferUtils.createByteBuffer(width * height * 16);

        Spatial scene = assetManager.loadModel(required("model"));
        WorldSettings world = scene.getControl(WorldSettings.class);
        if (world == null) {
            world = new WorldSettings();
            scene.addControl(world);
        }
        if (option("raw")) {
            try {
                world.setPostProcessing(new FilterPostProcessor(assetManager), world.getEditorOptions());
            } catch (IOException error) {
                throw new UncheckedIOException(error);
            }
        }
        Properties local = world.getSdfGiOverrides();
        Properties known = new Properties();
        new SDFGISettings().writeTo(known);
        for (String key : known.stringPropertyNames()) {
            if (System.getProperty(key) != null) {
                local.setProperty(key, System.getProperty(key));
            }
        }
        local.setProperty("sdfgi.enabled", "true");
        if (System.getProperty("sdfgi.spacing") != null) {
            local.setProperty("sdfgi.baseProbeSpacing", required("spacing"));
        }
        if (flags.contains("--voxel") || flags.contains("--moments")) {
            local.setProperty("sdfgi.voxelOcclusion", Boolean.toString(flags.contains("--voxel")));
        }
        SDFGISettings.load(assetManager).withOverrides(local);
        world.setSdfGiOverrides(local);
        rootNode.attachChild(scene);
        System.out.println("SDFGI_REPLAY " + output + " path=" + viewPort.getRenderPath()
                + " raw=" + option("raw") + " near=" + near + " far=" + far + " dir=" + direction);
    }

    @Override
    public void simpleUpdate(float tpf) {
        frame++;
        int outward = Math.min(travel, Math.max(0, frame - settle));
        int inward = Math.min(travel, Math.max(0, frame - 2 * settle - travel));
        // Integer route indices give identical coordinates in both directions.
        cam.setLocation(position.set(near).interpolateLocal(far, (outward - inward) / (float) travel));
        cam.lookAtDirection(direction, Vector3f.UNIT_Y);
    }

    @Override
    public void simpleRender(RenderManager manager) {
        if (frame == settle) {
            SDFGIAppState gi = stateManager.getState(SDFGIAppState.class, true);
            if (!gi.isEnabled() || gi.getLastProbeCount() == 0) {
                throw new IllegalStateException("No active SDFGI probes: " + gi.getStatus());
            }
            SDFGISettings active = gi.getEffectiveSettings();
            System.out.println("SDFGI_ACTIVE spacing=" + active.getBaseProbeSpacing()
                    + " voxel=" + active.isVoxelOcclusion() + " " + gi.getStatus());
            home = capture("near", null);
        } else if (frame == settle + travel / 2) {
            midpoint = capture("outbound", null);
        } else if (frame == settle + travel) {
            arrival = capture("far-arrival", null);
        } else if (frame == 2 * settle + travel) {
            capture("far", arrival);
        } else if (frame == 2 * settle + 2 * travel - travel / 2) {
            capture("inbound", midpoint);
        } else if (frame == 2 * settle + 2 * travel) {
            capture("near-arrival", home);
        } else if (frame == 3 * settle + 2 * travel) {
            capture("return", home);
            System.out.println("SDFGI_REPLAY_DONE " + output);
            stop();
        }
    }

    private int[] capture(String name, int[] reference) {
        renderer.readFrameBufferWithFormat(target, pixels.clear(), Image.Format.RGBA32F);
        int width = cam.getWidth();
        int height = cam.getHeight();
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        int[] rgb = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        int changed = 0;
        int max = 0;
        long total = 0;
        for (int i = 0; i < rgb.length; i++) {
            int index = (height - 1 - i / width) * width + i % width;
            int color = 0;
            for (int c = 0; c < 3; c++) {
                float linear = pixels.getFloat(i * 16 + c * 4);
                if (!Float.isFinite(linear)) {
                    throw new IllegalStateException("Non-finite pixel in " + name);
                }
                int code = srgb[Math.round(Math.max(0f, Math.min(1f, linear)) * 65535f)];
                color = (color << 8) | code;
                if (reference != null) {
                    int delta = Math.abs(code - ((reference[index] >> (16 - 8 * c)) & 255));
                    total += delta;
                    max = Math.max(max, delta);
                }
            }
            rgb[index] = color;
            if (reference != null && color != reference[index]) {
                changed++;
            }
        }
        try {
            ImageIO.write(image, "png", output.resolve(name + ".png").toFile());
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
        String wall = System.getProperty("sdfgi.wallCheck");
        if (wall != null && ("near".equals(name) || "return".equals(name))) {
            checkWall(name, image, wall);
        }
        if (reference != null) {
            System.out.printf(Locale.ROOT, "SDFGI_DRIFT %s frame=%d changed=%d mae=%.6f max=%d%n",
                    name, frame, changed, total / (3.0 * rgb.length), max);
        }
        return rgb;
    }

    // Row medians ignore isolated hot pixels while retaining a vertical seam.
    private static void checkWall(String name, BufferedImage image, String region) {
        int[] box = Arrays.stream(region.split(",", -1)).mapToInt(Integer::parseInt).toArray();
        if (box.length != 4 || box[0] < 0 || box[1] < 0 || box[2] < 2 || box[3] < 1
                || box[0] > image.getWidth() - box[2] || box[1] > image.getHeight() - box[3]) {
            throw new IllegalArgumentException("Expected wallCheck=x,y,width,height inside the capture");
        }
        double[] minima = new double[box[3]];
        double[] steps = new double[box[3]];
        for (int row = 0; row < box[3]; row++) {
            minima[row] = 255.0;
            double previous = 0.0;
            for (int x = 0; x < box[2]; x++) {
                int rgb = image.getRGB(box[0] + x, box[1] + row);
                double luma = 0.2126 * ((rgb >> 16) & 255) + 0.7152 * ((rgb >> 8) & 255)
                        + 0.0722 * (rgb & 255);
                minima[row] = Math.min(minima[row], luma);
                if (x != 0) {
                    steps[row] = Math.max(steps[row], Math.abs(luma - previous));
                }
                previous = luma;
            }
        }
        Arrays.sort(minima);
        Arrays.sort(steps);
        int low = (box[3] - 1) / 2;
        int high = box[3] / 2;
        double min = (minima[low] + minima[high]) * 0.5;
        double step = (steps[low] + steps[high]) * 0.5;
        System.out.printf(Locale.ROOT, "SDFGI_WALL %s region=%s min=%.3f step=%.3f%n", name, region, min, step);
        if (min < 1.0 || step > 16.0) {
            throw new AssertionError("Black band or sharp lighting step on the selected wall");
        }
    }

    @Override
    public void destroy() {
        if (target != null) {
            viewPort.setOutputFrameBuffer(null);
            target.dispose();
        }
        super.destroy();
    }

    @Override
    public void handleError(String message, Throwable error) {
        System.err.println(message);
        if (error != null) {
            error.printStackTrace();
        }
        System.exit(1);
    }

    private static final class FixedTimer extends Timer {
        private long ticks;

        @Override
        public long getResolution() {
            return 60;
        }

        @Override
        public long getTime() {
            return ticks;
        }

        @Override
        public float getFrameRate() {
            return 60f;
        }

        @Override
        public float getTimePerFrame() {
            return 1f / 60f;
        }

        @Override
        public void update() {
            ticks++;
        }

        @Override
        public void reset() {
            ticks = 0;
        }
    }
}
