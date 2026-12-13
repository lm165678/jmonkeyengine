/* Copyright (c) 2026 jMonkeyEngine. All rights reserved. */
package jme3test.light;

import com.jme3.app.SimpleApplication;
import com.jme3.app.StatsAppState;
import com.jme3.environment.gi.GiProbeData;
import com.jme3.environment.gi.GiProbeSet;
import com.jme3.environment.gi.GiProbeVolume;
import com.jme3.environment.gi.GiSceneBaker;
import com.jme3.light.DirectionalLight;
import com.jme3.light.EnvironmentLight;
import com.jme3.light.LightProbe;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.profile.AppProfiler;
import com.jme3.profile.AppStep;
import com.jme3.profile.SpStep;
import com.jme3.profile.VpStep;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.RenderPath;
import com.jme3.renderer.framegraph.FrameGraph;
import com.jme3.renderer.queue.RenderQueue;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mobility;
import com.jme3.scene.Node;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.shape.Box;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.texture.TextureCubeMap;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import static org.lwjgl.opengl.GL33.*;

/**
 * Probe-volume and local reflection gain regression. Entry point:
 * {@code jme3test.light.TestGiEnvironmentSpecular}. Requires desktop OpenGL 4.3
 * and float targets. Run {@code ./gradlew :jme3-examples:giEnvironmentSpecularSmoke}
 * or this class with {@code --verify --results directory}. No interactive controls.
 * All four paths, full/half GI, local reflection, diffuse/direct/emission
 * preservation, fallback and exact one/.05/zero/two/one restoration are checked.
 * The fixture bakes real constant-radiance GI and uses a synthetic environment
 * to isolate each lighting component. Low-level bindings are used only by this
 * diagnostic; ordinary applications load volume settings from J3O automatically.
 * <p>Add {@code --perf --path TiledDeferredGPU} for a 1920x1080 synthetic full-screen
 * receiver benchmark, 600 warm frames then 120 GPU timestamp/CPU submission
 * samples per block, ordered 1/.05/.05/1. Shader compilation, scalar switching,
 * readback and Windows presentation are excluded from measured spans. Timing is
 * not an actual-scene/window FPS guarantee. {@code --half} selects half GI.
 * Add {@code --local} to the benchmark for a local probe plus sky. Compare
 * against {@code --local --material-gi} to force the material-stage route.
 * {@code --prewarm 5000} warms each variant before the measured ABBA sequence.
 * Thread CPU samples use the JVM clock; on Windows zero-valued samples may mean
 * coarse timer resolution and must not be interpreted as zero rendering cost.
 * {@code --case name[,name]} selects cases; {@code --record-only} records old
 * shader resources without expecting the new gain to alter their pixels.
 * <pre>{@code
 * // 第一步：普通应用直接修改场景体积，不逐材质设置。
 * GiProbeVolume volume = new GiProbeVolume();
 * volume.setEnvironmentSpecularIntensity(0.05f);
 * rootNode.attachChild(volume);
 * // 第二步：在渲染线程调整已捕获的局部探针。默认 1，先调局部再混合天空。
 * // 同时有环境光和动态 GI 时，完整覆盖处的 0.05 倍率会作用于混合结果。
 * local.setIntensity(20f);
 * // 第三步：恢复两种镜面的原始强度，不需要重新烘焙。
 * local.setIntensity(1f);
 * volume.setEnvironmentSpecularIntensity(1f);
 * // 第四步：可切回材质阶段对照采样位置，两条路径共用相同的强度规则。
 * renderManager.setDeferredProbeGiInLighting(false);
 * renderManager.setDeferredProbeGiInLighting(true);
 * }</pre>
 * Construct/bind/close low-level GI resources only on the render thread; this
 * example disables automatic scene services before installing manual bindings.
 */
public final class TestGiEnvironmentSpecular extends SimpleApplication {
    private static final Vector3f ORIGIN = new Vector3f(-2, -2, -2);
    private static final float[] GAINS = {1, 0.05f, 0, 2, 1};
    private static final RenderPath[] PATHS = {RenderPath.Forward, RenderPath.Deferred,
        RenderPath.TiledDeferredCPU, RenderPath.TiledDeferredGPU};
    private final List<Case> cases = new ArrayList<>();
    private final Map<String, float[][]> results = new LinkedHashMap<>();
    private final List<List<String>> passLists = new ArrayList<>();
    private final List<Integer> targetCounts = new ArrayList<>();
    private Path directory = Path.of("build/gi-env-native-check/results");
    private RenderPath onlyPath;
    private boolean performance;
    private boolean benchmarkLocal;
    private boolean materialGi;
    private int gBufferAttachments;
    private boolean half;
    private int prewarm;
    private int preparationPhase;
    private int preparationFrame;
    private final ThreadMXBean threadCpu = ManagementFactory.getThreadMXBean();
    private long threadStart;
    private boolean recordOnly;
    private List<String> selectedCases;
    private int size = 64;
    private int height = 64;
    private int frame;
    private int step;
    private Geometry receiver;
    private Material material;
    private GiProbeData data;
    private GiProbeSet set;
    private GiProbeSet.Binding binding;
    private EnvironmentLight sky;
    private LightProbe local;
    private LightProbe secondLocal;
    private LightProbe thirdLocal;
    private DirectionalLight direct;
    private TextureCubeMap cube;
    private Texture2D covered;
    private Texture2D uncovered;
    private FrameBuffer target;
    private ByteBuffer pixels;
    private float[][] snapshots = new float[5][];
    private final List<PerfBlock> blocks = new ArrayList<>();
    private final ArrayDeque<Query> pending = new ArrayDeque<>();
    private int perfBlock = -1;
    private int blockFrame;
    private long cpuStart;
    private Query current;
    private boolean finishing;

    private static final class Case {
        String name;
        RenderPath path;
        boolean half;
        boolean bind = true;
        boolean gi = true;
        boolean outside;
        boolean sky = true;
        boolean local;
        float localIntensity = 1f;
        boolean overlap;
        boolean phong;
        boolean partialLocal;
        boolean mixedVolumes;
        boolean diffuse;
        boolean direct;
        boolean emission;
        boolean occlusion;
        int staticMap = -1;
        ColorRGBA color = ColorRGBA.Black;
        boolean applies() {
            return bind && gi && !outside && sky && staticMap != 0 && staticMap != 2;
        }
        String id() {
            return path + "-" + (half ? "half-" : "full-") + name;
        }
    }

    private static final class PerfBlock {
        float gain;
        final List<Double> cpu = new ArrayList<>();
        final List<Double> threadCpu = new ArrayList<>();
        final List<Double> gpu = new ArrayList<>();
        List<String> passes;
        int targets;
    }

    private static final class Query {
        int start;
        int end;
        int block;
    }

    public static void main(String[] args) {
        TestGiEnvironmentSpecular app = new TestGiEnvironmentSpecular();
        for (int index = 0; index < args.length; index++) {
            if (args[index].equals("--results")) {
                app.directory = Path.of(args[++index]);
            } else if (args[index].equals("--path")) {
                app.onlyPath = RenderPath.valueOf(args[++index]);
            } else if (args[index].equals("--perf")) {
                app.performance = true;
            } else if (args[index].equals("--local")) {
                app.benchmarkLocal = true;
            } else if (args[index].equals("--material-gi")) {
                app.materialGi = true;
            } else if (args[index].equals("--half")) {
                app.half = true;
            } else if (args[index].equals("--record-only")) {
                app.recordOnly = true;
            } else if (args[index].equals("--case")) {
                app.selectedCases = Arrays.asList(args[++index].split(","));
            } else if (args[index].equals("--prewarm")) {
                app.prewarm = Integer.parseInt(args[++index]);
            }
        }
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setAudioRenderer(null);
        settings.setGammaCorrection(false);
        settings.setVSync(false);
        settings.setFrameRate(-1);
        app.size = app.performance ? 1920 : 64;
        app.height = app.performance ? 1080 : 64;
        settings.setResolution(app.size, app.height);
        app.setSettings(settings);
        app.setShowSettings(false);
        Thread watchdog = new Thread(() -> {
            try {
                Thread.sleep(600000);
                System.err.println("GI_ENVIRONMENT_SPECULAR_TIMEOUT");
                System.exit(2);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        });
        watchdog.setDaemon(true);
        watchdog.start();
        app.start(JmeContext.Type.OffscreenSurface);
    }

    @Override
    public void simpleInitApp() {
        renderManager.setDeferredProbeGiInLighting(!materialGi);
        getSceneServices().setEnabled(false);
        setDisplayFps(false);
        setDisplayStatView(false);
        StatsAppState stats = stateManager.getState(StatsAppState.class);
        if (stats != null) {
            stateManager.detach(stats);
        }
        renderer.getStatistics().setEnabled(true);
        data = bake();
        cube = constantEnvironment();
        sky = new EnvironmentLight();
        sky.setIntensity(1);
        sky.setPrefilteredMap(cube);
        sky.setNbMipMaps(1);
        Vector3f[] coefficients = new Vector3f[9];
        for (int index = 0; index < coefficients.length; index++) {
            coefficients[index] = new Vector3f();
        }
        coefficients[0].set(1, 1, 1);
        sky.setShCoeffs(coefficients);
        sky.setReady(true);
        rootNode.addLight(sky);
        local = addReflection(1f);
        if (!performance) {
            secondLocal = addReflection(2f);
            thirdLocal = addReflection(6f);
        }
        direct = new DirectionalLight(new Vector3f(0, 0, -1), ColorRGBA.White);
        rootNode.addLight(direct);
        receiver = new Geometry("Probe environment specular receiver", new Box(performance ? 4 : 0.8f,
                performance ? 4 : 0.8f, 0.08f));
        float[] uv = new float[receiver.getMesh().getVertexCount() * 2];
        Arrays.fill(uv, 0.5f);
        receiver.getMesh().setBuffer(VertexBuffer.Type.TexCoord2, 2, uv);
        rootNode.attachChild(receiver);
        cam.setLocation(new Vector3f(0, 0, 2));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        target = new FrameBuffer(size, height, 1);
        target.setDepthBuffer(Image.Format.Depth);
        target.addColorTexture(new Texture2D(size, height, Image.Format.RGBA32F));
        target.setSrgb(false);
        viewPort.setOutputFrameBuffer(target);
        pixels = BufferUtils.createByteBuffer(size * height * 16);
        covered = lightmap(0.0625f * (float) Math.PI, 1);
        uncovered = lightmap(0, 0);
        if (performance) {
            initPerformance();
        } else {
            initCases();
        }
    }

    private GiProbeData bake() {
        Node scene = new Node("Uniform GI capture");
        Material unlit = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        unlit.setColor("Color", new ColorRGBA(0.0625f, 0.0625f, 0.0625f, 1));
        for (int axis = 0; axis < 3; axis++) {
            for (int sign : new int[]{-1, 1}) {
                Vector3f extent = new Vector3f(6, 6, 6);
                extent.set(axis, 0.1f);
                Geometry wall = new Geometry("Uniform radiance wall", new Box(extent.x, extent.y, extent.z));
                Vector3f position = new Vector3f();
                position.set(axis, sign * 6f);
                wall.setLocalTranslation(position);
                wall.setMaterial(unlit);
                scene.attachChild(wall);
            }
        }
        GiProbeVolume volume = new GiProbeVolume();
        volume.configure(new Vector3f(4, 4, 4), 2, 2, 2);
        volume.setLocalTranslation(ORIGIN);
        scene.attachChild(volume);
        scene.updateGeometricState();
        GiSceneBaker.Settings quality = new GiSceneBaker.Settings();
        quality.captureSize = 8;
        quality.radianceSamples = 256;
        quality.visibilityResolution = 4;
        quality.visibilitySamples = 16;
        quality.classifyProbes = false;
        quality.captureShadows = false;
        quality.captureSkyOcclusion = false;
        quality.compactStorage = false;
        return GiSceneBaker.bake(renderManager, scene, volume, quality, view -> { }, () -> false, count -> { });
    }

    private TextureCubeMap constantEnvironment() {
        ArrayList<ByteBuffer> faces = new ArrayList<>();
        for (int face = 0; face < 6; face++) {
            ByteBuffer bytes = BufferUtils.createByteBuffer(4 * 4 * 16);
            for (int pixel = 0; pixel < 16; pixel++) {
                bytes.putFloat(1).putFloat(0.75f).putFloat(0.5f).putFloat(1);
            }
            bytes.flip();
            faces.add(bytes);
        }
        TextureCubeMap value = new TextureCubeMap(new Image(Image.Format.RGBA32F, 4, 4, 0, faces, ColorSpace.Linear));
        value.setMinFilter(com.jme3.texture.Texture.MinFilter.BilinearNoMipMaps);
        return value;
    }

    private Texture2D lightmap(float value, float coverage) {
        ByteBuffer bytes = BufferUtils.createByteBuffer(16);
        bytes.putFloat(value).putFloat(value).putFloat(value).putFloat(coverage).flip();
        return new Texture2D(new Image(Image.Format.RGBA32F, 1, 1, bytes, ColorSpace.Linear));
    }

    private LightProbe addReflection(float intensity) {
        LightProbe probe = new LightProbe();
        probe.setPrefilteredMap(cube);
        probe.setNbMipMaps(1);
        probe.setShCoeffs(sky.getShCoeffs());
        probe.setPosition(Vector3f.ZERO);
        probe.getArea().setRadius(2);
        probe.setIntensity(intensity);
        probe.setReady(true);
        rootNode.addLight(probe);
        return probe;
    }

    private void initCases() {
        viewPort.setGBufferObserver((batch, surfaces) -> {
            gBufferAttachments = surfaces.getFrameBuffer().getNumColorTargets();
        });
        for (RenderPath path : PATHS) {
            if (onlyPath != null && onlyPath != path) {
                continue;
            }
            for (boolean halfGi : new boolean[]{false, true}) {
                if (halfGi && path == RenderPath.Forward) {
                    continue;
                }
                add(path, halfGi, "environment-only");
                add(path, halfGi, "colored-diffuse").color = new ColorRGBA(0.04f, 0.2f, 0.7f, 1);
                Case diffuse = add(path, halfGi, "sky-diffuse");
                diffuse.color = new ColorRGBA(0.2f, 0.2f, 0.2f, 1);
                diffuse.diffuse = true;
                add(path, halfGi, "no-binding").bind = false;
                add(path, halfGi, "outside").outside = true;
                add(path, halfGi, "GI-disabled").gi = false;
                Case localOnly = add(path, halfGi, "local-only");
                localOnly.sky = false;
                localOnly.local = true;
                add(path, halfGi, "local-and-environment").local = true;
                Case overlap = add(path, halfGi, "overlapping-locals");
                overlap.local = true;
                overlap.overlap = true;
                Case colored = add(path, halfGi, "local-colored-diffuse");
                colored.local = true;
                colored.color = new ColorRGBA(0.04f, 0.2f, 0.7f, 1);
                Case boosted = add(path, halfGi, "boosted-local");
                boosted.local = true;
                boosted.localIntensity = 20f;
                Case muted = add(path, halfGi, "muted-local");
                muted.local = true;
                muted.localIntensity = 0f;
                Case phong = add(path, halfGi, "phong-local-and-environment");
                phong.local = true;
                phong.phong = true;
                Case occluded = add(path, halfGi, "occluded-local-and-environment");
                occluded.local = true;
                occluded.occlusion = true;
                Case partial = add(path, halfGi, "partial-local-and-environment");
                partial.local = true;
                partial.localIntensity = 2f;
                partial.partialLocal = true;
                Case partialStatic = add(path, halfGi, "partial-local-static");
                partialStatic.local = true;
                partialStatic.partialLocal = true;
                partialStatic.staticMap = 1;
                add(path, halfGi, "mixed-volume-interior").mixedVolumes = true;
                Case directOnly = add(path, halfGi, "direct-only");
                directOnly.sky = false;
                directOnly.direct = true;
                Case emission = add(path, halfGi, "emission-only");
                emission.sky = false;
                emission.emission = true;
                Case additive = add(path, halfGi, "diffuse-direct-emission");
                additive.color = new ColorRGBA(0.2f, 0.2f, 0.2f, 1);
                additive.diffuse = true;
                additive.direct = true;
                additive.emission = true;
                add(path, halfGi, "static-covered").staticMap = 1;
                add(path, halfGi, "static-zero-coverage").staticMap = 0;
                add(path, halfGi, "static-missing-map").staticMap = 2;
                add(path, halfGi, "with-specular-occlusion").occlusion = true;
            }
        }
        if (selectedCases != null) {
            cases.removeIf(value -> !selectedCases.contains(value.name));
        }
    }

    private Case add(RenderPath path, boolean halfGi, String name) {
        Case value = new Case();
        value.path = path;
        value.half = halfGi;
        value.name = name;
        cases.add(value);
        return value;
    }

    private void configure(Case value, float gain) {
        if (binding != null) {
            binding.close();
            binding = null;
        }
        if (set != null) {
            set.close();
            set = null;
        }
        if (material == null || step % GAINS.length == 0 || performance) {
            if (value.phong) {
                material = new Material(assetManager, "Common/MatDefs/Light/Lighting.j3md");
                material.setBoolean("UseMaterialColors", true);
                material.setColor("Diffuse", ColorRGBA.Black);
                material.setColor("Ambient", ColorRGBA.Black);
                material.setColor("Specular", ColorRGBA.White);
                material.setFloat("Shininess", 16);
            } else {
                material = new Material(assetManager, "Common/MatDefs/Light/PBRLighting.j3md");
                material.setColor("BaseColor", value.color);
                material.setFloat("Metallic", 0);
                material.setFloat("Roughness", 0.6f);
            }
            if (value.emission) {
                material.setColor("Emissive", new ColorRGBA(0.03f, 0.06f, 0.09f, 1));
                material.setFloat("EmissiveIntensity", 1);
            }
            if (value.staticMap == 0 || value.staticMap == 1) {
                material.setTexture("GiStaticLightmap", value.staticMap == 1 ? covered : uncovered);
            }
            receiver.setMaterial(material);
        }
        if (value.bind) {
            GiProbeSet.Entry entry = new GiProbeSet.Entry(data, value.outside ? new Vector3f(100, 100, 100) : ORIGIN,
                    0, 1, false, false, false, false, gain);
            List<GiProbeSet.Entry> entries = new ArrayList<>();
            entries.add(entry);
            if (value.mixedVolumes) {
                entries.add(new GiProbeSet.Entry(data, ORIGIN.add(1, 0, 0), 0, 1,
                        false, false, false, false, 2));
            }
            set = new GiProbeSet(entries, 4096, 64L * 1024 * 1024);
            binding = set.bind(material, 0.05f);
        }
        material.setBoolean("GiEnabled", value.gi);
        receiver.setMobility(value.staticMap >= 0 ? Mobility.Static : Mobility.Dynamic);
        sky.setEnabled(value.sky);
        sky.setDiffuseEnabled(value.diffuse);
        local.setEnabled(value.local);
        local.setIntensity(value.localIntensity);
        if (!performance) {
            secondLocal.setEnabled(value.overlap);
            thirdLocal.setEnabled(value.overlap);
        }
        local.setPosition(value.partialLocal ? new Vector3f(0, 0, -1.72f) : Vector3f.ZERO);
        direct.setEnabled(value.direct);
        viewPort.setRenderPath(value.path);
        viewPort.setHalfResolutionProbeGi(value.half);
        viewPort.setGiSpecularOcclusionEnabled(value.occlusion);
    }

    @Override
    public void simpleUpdate(float tpf) {
        if (performance) {
            updatePerformance();
        } else if (frame % 3 == 0) {
            gBufferAttachments = 0;
            configure(cases.get(step / GAINS.length), GAINS[step % GAINS.length]);
        }
    }

    @Override
    public void simpleRender(RenderManager manager) {
        if (performance) {
            renderPerformance();
            return;
        }
        if (frame++ % 3 != 2) {
            return;
        }
        try {
            Case value = cases.get(step / GAINS.length);
            if (!recordOnly && value.path != RenderPath.Forward && value.local && value.staticMap < 0) {
                // This fixture has one draw. Location 6 must belong to that receiver.
                boolean validLayout = materialGi ? gBufferAttachments == 5 || gBufferAttachments == 6
                        : gBufferAttachments == 7;
                if (!validLayout) {
                    throw new AssertionError(value.id() + " unexpected GBuffer attachment count " + gBufferAttachments);
                }
            }
            pixels.clear();
            renderer.readFrameBufferWithFormat(target, pixels, Image.Format.RGBA32F);
            float[] sample = new float[size * height * 4];
            pixels.asFloatBuffer().get(sample);
            snapshots[step % GAINS.length] = sample;
            FrameGraph graph = manager.getViewPortFrameGraph(viewPort);
            passLists.add(new ArrayList<>(graph.getExecutedPasses()));
            targetCounts.add(graph.getPoolStats().transientAllocations + graph.getPoolStats().persistentAllocations);
            if (step % GAINS.length == GAINS.length - 1) {
                check(value);
                snapshots = new float[5][];
                passLists.clear();
                targetCounts.clear();
            }
            step++;
            if (step == cases.size() * GAINS.length) {
                checkPaths();
                System.out.println("GI_ENVIRONMENT_SPECULAR_PASS cases=" + cases.size() + " stages=5 restoration=exact");
                stop();
            }
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private void check(Case value) throws Exception {
        for (int stage = 1; stage < GAINS.length; stage++) {
            if (!passLists.get(stage).equals(passLists.get(0)) || !targetCounts.get(stage).equals(targetCounts.get(0))) {
                throw new AssertionError(value.id() + " changed passes or allocated targets");
            }
        }
        for (int pixel = 0; pixel < snapshots[0].length; pixel++) {
            if (Float.floatToRawIntBits(snapshots[0][pixel]) != Float.floatToRawIntBits(snapshots[4][pixel])) {
                throw new AssertionError(value.id() + " did not restore exact pixel " + pixel);
            }
            for (int stage = 1; stage < 4; stage++) {
                float expected = !recordOnly && value.applies() && pixel % 4 != 3
                        ? snapshots[2][pixel] + GAINS[stage] * (snapshots[0][pixel] - snapshots[2][pixel]) : snapshots[0][pixel];
                near(value.id() + " gain=" + GAINS[stage] + " pixel=" + pixel,
                        expected, snapshots[stage][pixel], tolerance(value.path, expected));
            }
        }
        if (value.name.equals("environment-only") && center(snapshots[0], 0) < 0.005f) {
            throw new AssertionError("Empty environment response");
        }
        if (!recordOnly && (value.name.equals("environment-only") || value.mixedVolumes)) {
            near(value.id() + " zero eliminates sky specular", 0, center(snapshots[2], 0), 0.00001f);
            near(value.id() + " actual 0.05 multiplier", center(snapshots[0], 0) * 0.05f,
                    center(snapshots[1], 0), tolerance(value.path, center(snapshots[1], 0)));
        }
        if (!recordOnly && value.local && value.sky && value.staticMap < 0) {
            if (value.color.equals(ColorRGBA.Black)) {
                near(value.id() + " zero eliminates mixed specular", 0, center(snapshots[2], 0), 0.00001f);
            }
            if (value.localIntensity == 0f) {
                near(value.id() + " muted probe retains coverage", 0, center(snapshots[0], 0), 0.00001f);
            } else if (!value.occlusion && center(snapshots[0], 0) < 0.005f) {
                throw new AssertionError(value.id() + " missing reflection");
            }
            if (value.name.equals("boosted-local") || value.overlap || value.partialLocal) {
                float[][] unscaled = results.get(value.id().replace(value.name, "local-and-environment"));
                if (unscaled != null) {
                    if (value.overlap) {
                        // Coincident probes have equal weights. (1 + 2 + 6) / 3 = 3.
                        near(value.id() + " per-probe gain", 3f * unscaled[0][0], center(snapshots[0], 0),
                                tolerance(value.path, 3f * unscaled[0][0]));
                    } else if (value.partialLocal) {
                        near(value.id() + " partial coverage", 1.5f * unscaled[0][0], center(snapshots[0], 0),
                                0.01f * unscaled[0][0]);
                    } else {
                        near(value.id() + " 20 times 0.05", unscaled[0][0], center(snapshots[1], 0),
                                tolerance(value.path, unscaled[0][0]));
                    }
                }
            }
        }
        if (!recordOnly && value.partialLocal && value.staticMap >= 0) {
            float base = center(snapshots[0], 0);
            float floor = center(snapshots[2], 0);
            if (floor < base * 0.3f || floor > base * 0.7f) {
                throw new AssertionError(value.id() + " does not exercise partial local coverage: " + floor + "/" + base);
            }
        }
        if (value.half && !materialGi && !recordOnly
                && (value.name.equals("environment-only") || (value.local && value.staticMap < 0))
                && passLists.get(0).stream().noneMatch(name -> name.contains("GI/HalfEvaluate"))) {
            throw new AssertionError(value.id() + " requested half GI was not evaluated");
        }
        float[][] centers = new float[GAINS.length][3];
        Files.createDirectories(directory);
        for (int stage = 0; stage < GAINS.length; stage++) {
            for (int channel = 0; channel < 3; channel++) {
                centers[stage][channel] = center(snapshots[stage], channel);
            }
            ByteBuffer bytes = ByteBuffer.allocate(snapshots[stage].length * 4).order(ByteOrder.LITTLE_ENDIAN);
            bytes.asFloatBuffer().put(snapshots[stage]);
            Files.write(directory.resolve(value.id() + "-" + stage + ".rgba32f"), bytes.array());
        }
        results.put(value.id(), centers);
        Files.writeString(directory.resolve(value.id() + ".passes.txt"), String.join("\n", passLists.get(0)));
        System.out.println("GI_ENV_CASE " + value.id() + " values=" + Arrays.deepToString(centers)
                + " passes=" + passLists.get(0).size() + " targets=" + targetCounts.get(0));
    }

    private static float tolerance(RenderPath path, float magnitude) {
        return path == RenderPath.Forward ? 0.00002f
                : Math.scalb(1f, Math.max(-14, Math.getExponent(Math.abs(magnitude))) - 10) * 3 + 0.000002f;
    }

    private float center(float[] sample, int channel) {
        float result = 0;
        for (int y = size / 2 - 2; y < size / 2 + 2; y++) {
            for (int x = size / 2 - 2; x < size / 2 + 2; x++) {
                result += sample[(y * size + x) * 4 + channel];
            }
        }
        return result / 16;
    }

    private void checkPaths() throws Exception {
        StringBuilder summary = new StringBuilder();
        for (Map.Entry<String, float[][]> result : results.entrySet()) {
            summary.append(result.getKey()).append('=').append(Arrays.deepToString(result.getValue())).append('\n');
            if (result.getKey().startsWith("Forward")) {
                continue;
            }
            String reference = result.getKey().replaceFirst("^[^-]+-(full|half)-", "Forward-full-");
            float[][] expected = results.get(reference);
            if (expected == null) {
                continue;
            }
            for (int stage = 0; stage < GAINS.length; stage++) {
                for (int channel = 0; channel < 3; channel++) {
                    near(result.getKey() + " Forward parity", expected[stage][channel], result.getValue()[stage][channel],
                            tolerance(RenderPath.Deferred, expected[stage][channel]) * 2);
                }
            }
        }
        Files.writeString(directory.resolve("centers.txt"), summary);
        for (Case value : cases) {
            if (recordOnly) {
                break;
            }
            if (value.name.equals("colored-diffuse") || value.name.equals("local-colored-diffuse")
                    || value.name.equals("sky-diffuse") || value.name.equals("diffuse-direct-emission")) {
                float[][] sample = results.get(value.id());
                float[][] skyOnly = results.get(value.path + "-" + (value.half ? "half-" : "full-") + "environment-only");
                if (skyOnly == null) {
                    continue;
                }
                for (int channel = 0; channel < 3; channel++) {
                    near(value.id() + " retains diffuse/direct/emission", skyOnly[0][channel],
                            sample[0][channel] - sample[2][channel], tolerance(value.path, sample[0][channel]) * 2);
                }
            }
        }
    }

    private static void near(String label, float expected, float actual, float tolerance) {
        if (!Float.isFinite(actual) || Math.abs(expected - actual) > tolerance) {
            throw new AssertionError(label + " expected=" + expected + " actual=" + actual + " tolerance=" + tolerance);
        }
    }

    private void initPerformance() {
        for (float gain : new float[]{1, 0.05f, 0.05f, 1}) {
            PerfBlock block = new PerfBlock();
            block.gain = gain;
            blocks.add(block);
        }
        setAppProfiler(new AppProfiler() {
            public void appStep(AppStep step) {
                if (step == AppStep.RenderFrame && perfBlock >= 0 && blockFrame >= 600 && !finishing) {
                    current = new Query();
                    current.block = perfBlock;
                    current.start = glGenQueries();
                    current.end = glGenQueries();
                    glQueryCounter(current.start, GL_TIMESTAMP);
                    cpuStart = System.nanoTime();
                    threadStart = threadCpu.isCurrentThreadCpuTimeSupported() ? threadCpu.getCurrentThreadCpuTime() : -1;
                }
            }
            public void appSubStep(String... values) {
            }
            public void vpStep(VpStep step, com.jme3.renderer.ViewPort viewport, RenderQueue.Bucket bucket) {
            }
            public void spStep(SpStep step, String... values) {
            }
        });
    }

    private void updatePerformance() {
        pollQueries();
        if (preparationPhase < 2 && prewarm > 0) {
            if (preparationFrame == 0) {
                Case value = new Case();
                value.name = "preparation";
                value.local = benchmarkLocal;
                value.path = onlyPath == null ? RenderPath.TiledDeferredGPU : onlyPath;
                value.half = half;
                value.color = new ColorRGBA(0.1f, 0.2f, 0.5f, 1);
                configure(value, preparationPhase == 0 ? 1 : 0.05f);
                System.out.println("GI_ENV_PREWARM phase=" + preparationPhase + " frames=" + prewarm);
            }
            preparationFrame++;
            if (preparationFrame == prewarm) {
                preparationPhase++;
                preparationFrame = 0;
            }
            return;
        }
        if (finishing) {
            if (pending.isEmpty()) {
                reportPerformance();
                stop();
            }
            return;
        }
        if (perfBlock < 0 || blockFrame == 720) {
            perfBlock++;
            if (perfBlock == blocks.size()) {
                finishing = true;
                return;
            }
            blockFrame = 0;
            Case value = new Case();
            value.name = "performance";
            value.local = benchmarkLocal;
            value.path = onlyPath == null ? RenderPath.TiledDeferredGPU : onlyPath;
            value.half = half;
            value.color = new ColorRGBA(0.1f, 0.2f, 0.5f, 1);
            configure(value, blocks.get(perfBlock).gain);
            System.out.println("GI_ENV_PERF_BEGIN block=" + perfBlock + " gain=" + blocks.get(perfBlock).gain);
        }
    }

    private void renderPerformance() {
        if (current != null) {
            blocks.get(current.block).cpu.add((System.nanoTime() - cpuStart) * 1e-6);
            blocks.get(current.block).threadCpu.add(threadStart < 0 ? -1 : (threadCpu.getCurrentThreadCpuTime() - threadStart) * 1e-6);
            glQueryCounter(current.end, GL_TIMESTAMP);
            pending.add(current);
            current = null;
        }
        if (!finishing && perfBlock >= 0) {
            blockFrame++;
            if (blockFrame == 720) {
                FrameGraph graph = renderManager.getViewPortFrameGraph(viewPort);
                PerfBlock block = blocks.get(perfBlock);
                block.passes = new ArrayList<>(graph.getExecutedPasses());
                block.targets = graph.getPoolStats().transientAllocations + graph.getPoolStats().persistentAllocations;
            }
        }
    }

    private void pollQueries() {
        while (!pending.isEmpty() && glGetQueryObjecti(pending.peek().end, GL_QUERY_RESULT_AVAILABLE) != GL_FALSE) {
            Query query = pending.remove();
            double gpu = (glGetQueryObjectui64(query.end, GL_QUERY_RESULT) - glGetQueryObjectui64(query.start, GL_QUERY_RESULT)) * 1e-6;
            blocks.get(query.block).gpu.add(gpu);
            glDeleteQueries(query.start);
            glDeleteQueries(query.end);
        }
    }

    private void reportPerformance() {
        try {
            Files.createDirectories(directory);
            StringBuilder csv = new StringBuilder("block,gain,sample,cpuMs,gpuMs,threadCpuMs\n");
            for (int index = 0; index < blocks.size(); index++) {
                PerfBlock block = blocks.get(index);
                if (!block.passes.equals(blocks.get(0).passes) || block.targets != blocks.get(0).targets) {
                    throw new AssertionError("Performance mode changed passes/target count");
                }
                for (int sample = 0; sample < block.gpu.size(); sample++) {
                    csv.append(index).append(',').append(block.gain).append(',').append(sample).append(',')
                            .append(block.cpu.get(sample)).append(',').append(block.gpu.get(sample)).append(',')
                            .append(block.threadCpu.get(sample)).append('\n');
                }
                System.out.println("GI_ENV_PERF_BLOCK block=" + index + " gain=" + block.gain + " samples=" + block.gpu.size()
                        + " cpuMedian=" + median(block.cpu) + " threadCpuMedian=" + median(block.threadCpu) + " gpuMedian=" + median(block.gpu)
                        + " passes=" + block.passes.size() + " targets=" + block.targets);
            }
            Files.writeString(directory.resolve("timing.csv"), csv);
            System.out.println("GI_ENV_PERF_PASS presentation=false warm=600 samples=120 resolution=1920x1080 path=" + onlyPath + " half=" + half);
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static double median(List<Double> values) {
        List<Double> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        return sorted.get(sorted.size() / 2);
    }

    @Override
    public void handleError(String message, Throwable failure) {
        failure.printStackTrace();
        System.exit(1);
    }

    @Override
    public void destroy() {
        if (binding != null) {
            binding.close();
        }
        if (set != null) {
            set.close();
        }
        if (data != null) {
            data.dispose();
        }
        if (cube != null) {
            cube.getImage().dispose();
        }
        if (covered != null) {
            covered.getImage().dispose();
            uncovered.getImage().dispose();
        }
        if (target != null) {
            target.dispose();
            target.getColorTarget().getTexture().getImage().dispose();
        }
        super.destroy();
    }
}
