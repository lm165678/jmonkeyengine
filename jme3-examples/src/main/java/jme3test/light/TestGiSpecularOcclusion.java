package jme3test.light;

import com.jme3.app.SimpleApplication;
import com.jme3.environment.gi.GiProbeData;
import com.jme3.environment.gi.GiProbeVolume;
import com.jme3.environment.gi.GiSceneBaker;
import com.jme3.input.KeyInput;
import com.jme3.input.controls.ActionListener;
import com.jme3.input.controls.KeyTrigger;
import com.jme3.light.DirectionalLight;
import com.jme3.light.LightProbe;
import com.jme3.light.SkyLight;
import com.jme3.material.MatParam;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.FastMath;
import com.jme3.math.Vector2f;
import com.jme3.math.Vector3f;
import com.jme3.post.WorldSettings;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.RenderPath;
import com.jme3.renderer.deferred.DeferredPipeline;
import com.jme3.renderer.deferred.TiledDeferredProcessor;
import com.jme3.renderer.gpuscene.GpuScenePipeline;
import com.jme3.renderer.framegraph.FrameGraph;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mobility;
import com.jme3.scene.Node;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.shape.Box;
import com.jme3.scene.shape.Sphere;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.TextureCubeMap;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Four-path PBR example of optional corrected reflection sampling and GI-driven
 * environment specular occlusion. The option defaults off, preserving the
 * pre-change reflection sampling and shading work. Scene services restore the
 * saved WorldSettings choice automatically after a J3O is loaded and attached.
 * The viewport policy selects a shader macro without changing source materials
 * or adding scene overrides, so GPU Scene registration is retained.
 * The saved roughness range defaults to 0.1 to 0.3: smooth reflections are
 * preserved below the start, and rough surfaces use the full GI estimate above
 * the end. Between them, the weight changes smoothly. Runtime range edits do
 * not require a new shader variant or a material update.
 * Raising the luminance threshold extends attenuation into brighter GI.
 * Strength zero bypasses attenuation but keeps the enabled sampling corrections.
 * Deferred lighting reuses its existing incident-GI result and storage; enabling
 * this option does not add a Probe query to the GBuffer stage.
 * As with other shader defines, first use can compile a shader variant.
 * Entry point: {@link #main}. Requires desktop OpenGL 4.3 and float render
 * targets. O toggles the reflection option, G toggles diffuse GI, P cycles the
 * four rendering paths, H toggles half-resolution deferred GI, and R switches the center
 * sphere between rough and smooth. The left sphere stays smooth and the right
 * sphere is a rough dielectric. The synthetic environment isolates the response;
 * application materials normally use SkyFactory and captured Reflection Probes.
 * Run {@code gradlew :jme3-examples:giSpecularOcclusionSmoke} for native,
 * linear RGBA32F checks without exposure, tone mapping or post-processing.
 * The smoke checks total/separated sky, unit conventions, albedo independence,
 * smooth metals, local/sky composition, full/half deferred GI, custom material
 * strength/luminance/range, non-unit material AO, fallback and reversible switching
 * in all four paths.
 * Each case checks numeric attenuation as well as exact off/on/off restoration.
 * Record a same-path legacy off baseline with {@code --verify --record-off DIR}
 * using the old engine, then run {@code --verify --compare-off DIR} with the new
 * engine. Those optional files contain little-endian linear RGBA32F samples.
 * Add {@code --path Deferred}, {@code --path TiledDeferredCPU}, or
 * {@code --path TiledDeferredGPU} to verify one path without repeating the others.
 * {@code --case NAME[,NAME]} selects existing cases for a focused regression.
 * {@code --results DIR} writes each case's off/on/restored RGBA32F and JSON
 * summary for comparisons between paths. Deferred unchanged-output comparisons
 * allow one RGBA16F ULP plus float arithmetic error; legacy-off and restoration
 * comparisons remain exact.
 * This is a low-frequency approximation, not scene-ray visibility.
 * <pre>{@code
 * // 第一步：在 SDK 设置 GI specular occlusion 并保存 J3O。
 * // 第二步：普通加载并挂载后，SimpleApplication 自动应用保存的开关。
 * Spatial scene = assetManager.loadModel("Scenes/World.j3o");
 * rootNode.attachChild(scene);
 * // 第三步：也可以在应用线程调整已加载场景；没有配置时才新建。
 * WorldSettings world = scene.getControl(WorldSettings.class);
 * if (world == null) {
 *     world = new WorldSettings();
 *     scene.addControl(world);
 * }
 * // 默认 0.1 以下保留光滑反射，0.3 以上应用完整估计；中间平滑过渡。
 * world.setGiSpecularOcclusionRoughnessRange(0.1f, 0.3f);
 * world.setGiSpecularOcclusionEnabled(true);
 * // 关闭恢复原 shader 变体，无须重新烘焙或修改材质。
 * world.setGiSpecularOcclusionEnabled(false);
 * // 第四步：手动管理视口时先禁用自动服务，再直接设置视口策略。
 * getSceneServices().setEnabled(false);
 * viewPort.setGiSpecularOcclusionRoughnessRange(0.1f, 0.3f);
 * viewPort.setGiSpecularOcclusionEnabled(true);
 * viewPort.setGiSpecularOcclusionEnabled(false);
 * // 第五步：选择实际待验收管线；延迟路径复用已有 GI，不增加 GBuffer 探针查询。
 * viewPort.setRenderPath(RenderPath.TiledDeferredGPU);
 * viewPort.setHalfResolutionProbeGi(true);
 * viewPort.setGiSpecularOcclusionEnabled(true);
 * // 仍可关闭并恢复旧变体；不需要改逐材质开关或重新烘焙。
 * viewPort.setGiSpecularOcclusionEnabled(false);
 * // shader 有效默认值：强度 1、E/pi 亮度阈值 0.125、粗糙度过渡 (0.1, 0.3)。
 * // 范围必须满足有限数值 0 <= start < end <= 1，并随场景保存。
 * // 视口统一控制宏和粗糙度范围；不需要逐个设置材质参数。
 * // 场景移除或自动服务关闭后恢复关闭状态，捕获视口独立保持默认关闭。
 * // 无有效 GI 覆盖时仅应用采样修正，不施加 GI 衰减。
 * // 默认范围下，粗糙度不高于 0.1 的光滑材质不衰减。
 * // 显式 GI binding 的使用者须先关闭 binding，再释放自己拥有的探针数据。
 * }</pre>
 */
public final class TestGiSpecularOcclusion extends SimpleApplication {
    private static final int SIZE = 64;
    private static final float THRESHOLD = 0.125f;
    private static final Vector3f ORIGIN = new Vector3f(-2f, -2f, -2f);
    private static final RenderPath[] PATHS = {RenderPath.Forward, RenderPath.Deferred,
        RenderPath.TiledDeferredCPU, RenderPath.TiledDeferredGPU};
    private final boolean verify;
    private final List<GiProbeData> data = new ArrayList<>();
    private final List<GiProbeData.Binding> bindings = new ArrayList<>();
    private final List<Case> cases = new ArrayList<>();
    private final Map<String, float[]> results = new LinkedHashMap<>();
    private Geometry receiver;
    private Material centerMaterial;
    private SkyLight sky;
    private LightProbe local;
    private DirectionalLight direct;
    private FrameBuffer target;
    private TextureCubeMap environment;
    private Texture2D staticCovered;
    private Texture2D staticEmpty;
    private Texture2D ambientOcclusion;
    private int frame;
    private int test;
    private float[][] snapshots = new float[3][];
    private boolean giEnabled = true;
    private boolean roughCenter = true;
    private boolean featureEnabled = true;
    private List<MatParam> baselineParameters;
    private Path recordOff;
    private Path compareOff;
    private Path resultDirectory;
    private List<RenderPath> verificationPaths = Arrays.asList(PATHS);
    private List<String> verificationCases;
    private int demoPath;
    private boolean halfGi;
    private int gbufferAttachments;
    private final int[] attachments = new int[3];
    private final int[] pooledTargets = new int[3];
    private final int[] persistentTargets = new int[3];
    private final List<List<String>> executedPasses = new ArrayList<>();

    private static final class Case {
        final String name;
        final int volume;
        final int source;
        float roughness = 0.6f;
        float metallic;
        float strength = 1f;
        float luminance = THRESHOLD;
        float roughnessStart = 0.1f;
        float roughnessEnd = 0.3f;
        ColorRGBA albedo = ColorRGBA.Black;
        boolean gi = true;
        boolean outside;
        boolean skyDiffuse;
        boolean direct;
        boolean emission;
        boolean bakeBounce;
        boolean defaultsOnly;
        boolean authoredBoolean;
        int staticMap = -1;
        boolean halfGi;
        boolean ao;
        RenderPath path = RenderPath.Forward;

        Case(String name, int volume, int source) {
            this.name = name;
            this.volume = volume;
            this.source = source;
        }

        Case copy(RenderPath selected, boolean half) {
            Case value = new Case(name, volume, source);
            value.roughness = roughness;
            value.metallic = metallic;
            value.strength = strength;
            value.luminance = luminance;
            value.roughnessStart = roughnessStart;
            value.roughnessEnd = roughnessEnd;
            value.albedo = albedo;
            value.gi = gi;
            value.outside = outside;
            value.skyDiffuse = skyDiffuse;
            value.direct = direct;
            value.emission = emission;
            value.bakeBounce = bakeBounce;
            value.defaultsOnly = defaultsOnly;
            value.authoredBoolean = authoredBoolean;
            value.staticMap = staticMap;
            value.path = selected;
            value.halfGi = half;
            value.ao = ao;
            return value;
        }

        String id() {
            return path + "-" + (halfGi ? "halfGI-" : "fullGI-") + name;
        }
    }

    public TestGiSpecularOcclusion() {
        this(false);
    }

    private TestGiSpecularOcclusion(boolean verify) {
        this.verify = verify;
    }

    public static void main(String[] args) {
        boolean verify = Arrays.asList(args).contains("--verify");
        TestGiSpecularOcclusion app = new TestGiSpecularOcclusion(verify);
        for (int index = 0; index < args.length; index++) {
            if ("--record-off".equals(args[index])) {
                app.recordOff = Path.of(args[++index]);
            } else if ("--compare-off".equals(args[index])) {
                app.compareOff = Path.of(args[++index]);
            } else if ("--path".equals(args[index])) {
                RenderPath selected = RenderPath.valueOf(args[++index]);
                if (!Arrays.asList(PATHS).contains(selected)) {
                    throw new IllegalArgumentException("Unsupported verification path: " + selected);
                }
                app.verificationPaths = Arrays.asList(selected);
            } else if ("--results".equals(args[index])) {
                app.resultDirectory = Path.of(args[++index]);
            } else if ("--case".equals(args[index])) {
                app.verificationCases = Arrays.asList(args[++index].split(","));
            }
        }
        if ((app.recordOff != null || app.compareOff != null) && !verify) {
            throw new IllegalArgumentException("Off-baseline files require --verify");
        }
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setAudioRenderer(null);
        settings.setGammaCorrection(false);
        settings.setVSync(false);
        settings.setFrameRate(verify ? -1 : 60);
        settings.setResolution(verify ? SIZE : 1000, verify ? SIZE : 650);
        settings.setTitle("GI specular occlusion: O occlusion / G GI / R roughness / P path / H half GI");
        app.setSettings(settings);
        app.setShowSettings(false);
        if (verify) {
            Thread watchdog = new Thread(() -> {
                try {
                    Thread.sleep(900000L);
                    System.err.println("GI_SPECULAR_OCCLUSION_TIMEOUT");
                    System.exit(1);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }, "GI specular smoke timeout");
            watchdog.setDaemon(true);
            watchdog.start();
        }
        app.start(verify ? JmeContext.Type.OffscreenSurface : JmeContext.Type.Display);
    }

    @Override
    public void simpleInitApp() {
        getSceneServices().setEnabled(false);
        viewPort.setRenderPath(RenderPath.Forward);
        setDisplayFps(false);
        setDisplayStatView(false);
        data.add(bake(0.0625f, false, true));
        data.add(bake(1f, false, true));
        data.add(bake(0.0625f, true, true));
        data.add(bake(0f, true, false));
        environment = constantEnvironment();
        sky = new SkyLight();
        // Quantitative lighting fixtures use an explicit unit reference.
        sky.setIntensity(1f);
        sky.setPrefilteredMap(environment);
        sky.setNbMipMaps(1);
        Vector3f[] sh = new Vector3f[9];
        for (int i = 0; i < sh.length; i++) {
            sh[i] = new Vector3f();
        }
        sh[0].set(1f, 1f, 1f);
        sky.setShCoeffs(sh);
        sky.setReady(true);
        rootNode.addLight(sky);
        local = new LightProbe();
        local.setPrefilteredMap(environment);
        local.setNbMipMaps(1);
        local.setShCoeffs(sh);
        local.setPosition(new Vector3f(0f, 0f, -0.82f));
        local.getArea().setRadius(1f);
        local.setReady(true);
        rootNode.addLight(local);
        direct = new DirectionalLight(new Vector3f(0f, 0f, -1f), ColorRGBA.White);
        rootNode.addLight(direct);
        if (verify) {
            initSmoke();
        } else {
            initDemo();
        }
    }

    private GiProbeData bake(float radiance, boolean separated, boolean enclosed) {
        Node fixture = new Node("Uniform radiance capture fixture");
        if (enclosed) {
            Material unlit = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
            unlit.setColor("Color", new ColorRGBA(radiance, radiance, radiance, 1f));
            for (int axis = 0; axis < 3; axis++) {
                for (int sign : new int[]{-1, 1}) {
                    Vector3f half = new Vector3f(6f, 6f, 6f);
                    half.set(axis, 0.1f);
                    Geometry wall = new Geometry("Uniform wall", new Box(half.x, half.y, half.z));
                    Vector3f position = new Vector3f();
                    position.set(axis, sign * 6f);
                    wall.setLocalTranslation(position);
                    wall.setMaterial(unlit);
                    fixture.attachChild(wall);
                }
            }
        }
        GiProbeVolume volume = new GiProbeVolume();
        volume.configure(new Vector3f(4f, 4f, 4f), 2, 2, 2);
        volume.setLocalTranslation(ORIGIN);
        fixture.attachChild(volume);
        fixture.updateGeometricState();
        GiSceneBaker.Settings quality = new GiSceneBaker.Settings();
        quality.captureSize = 8;
        quality.radianceSamples = 512;
        quality.visibilityResolution = 4;
        quality.visibilitySamples = 16;
        quality.classifyProbes = false;
        quality.captureShadows = false;
        quality.captureSkyOcclusion = false;
        quality.compactStorage = false;
        quality.separateSky = separated;
        quality.background = new ColorRGBA(radiance, radiance, radiance, 1f);
        GiProbeData baked = GiSceneBaker.bake(renderManager, fixture, volume, quality,
                viewport -> { }, () -> false, count -> { });
        if (enclosed) {
            float response = baked.evaluateProbeIrradiance(0, Vector3f.UNIT_Z, new Vector3f()).x / FastMath.PI;
            near("Baked E/pi calibration", radiance, response, 0.003f);
        }
        return baked;
    }

    private TextureCubeMap constantEnvironment() {
        ArrayList<ByteBuffer> faces = new ArrayList<>();
        for (int face = 0; face < 6; face++) {
            ByteBuffer bytes = BufferUtils.createByteBuffer(4 * 4 * 16);
            for (int pixel = 0; pixel < 16; pixel++) {
                bytes.putFloat(1f).putFloat(1f).putFloat(1f).putFloat(1f);
            }
            bytes.flip();
            faces.add(bytes);
        }
        TextureCubeMap cube = new TextureCubeMap(new Image(Image.Format.RGBA32F,
                4, 4, 0, faces, ColorSpace.Linear));
        cube.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        return cube;
    }

    private Material material(ColorRGBA color, float metallic, float roughness) {
        Material material = new Material(assetManager, "Common/MatDefs/Light/PBRLighting.j3md");
        material.setColor("BaseColor", color);
        material.setFloat("Metallic", metallic);
        material.setFloat("Roughness", roughness);
        return material;
    }

    private void initDemo() {
        direct.setEnabled(false);
        local.setEnabled(false);
        sky.setDiffuseEnabled(false);
        for (int i = 0; i < 3; i++) {
            Geometry sphere = new Geometry("GI sample " + i, new Sphere(48, 64, 0.7f));
            sphere.setLocalTranslation((i - 1) * 1.6f, 0f, 0f);
            sphere.setMobility(Mobility.Dynamic);
            Material material = material(i == 2 ? new ColorRGBA(0.02f, 0.1f, 0.7f, 1f)
                    : new ColorRGBA(1f, 0.65f, 0.15f, 1f), i == 2 ? 0f : 1f, i == 0 ? 0.05f : 0.6f);
            sphere.setMaterial(material);
            bindings.add(data.get(0).bind(material, ORIGIN, 0f));
            rootNode.attachChild(sphere);
            if (i == 1) {
                centerMaterial = material;
            }
        }
        viewPort.setGiSpecularOcclusionEnabled(true);
        cam.setLocation(new Vector3f(0f, 0f, 6f));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        flyCam.setMoveSpeed(3f);
        inputManager.addMapping("Occlusion", new KeyTrigger(KeyInput.KEY_O));
        inputManager.addMapping("GI", new KeyTrigger(KeyInput.KEY_G));
        inputManager.addMapping("Roughness", new KeyTrigger(KeyInput.KEY_R));
        inputManager.addMapping("Path", new KeyTrigger(KeyInput.KEY_P));
        inputManager.addMapping("HalfGI", new KeyTrigger(KeyInput.KEY_H));
        inputManager.addListener((ActionListener) (name, pressed, tpf) -> {
            if (!pressed) {
                return;
            }
            if ("Occlusion".equals(name)) {
                featureEnabled = !featureEnabled;
                viewPort.setGiSpecularOcclusionEnabled(featureEnabled);
            } else if ("GI".equals(name)) {
                giEnabled = !giEnabled;
                for (com.jme3.scene.Spatial spatial : rootNode.getChildren()) {
                    if (spatial instanceof Geometry) {
                        ((Geometry) spatial).getMaterial().setBoolean("GiEnabled", giEnabled);
                    }
                }
            } else if ("Path".equals(name)) {
                demoPath = (demoPath + 1) % PATHS.length;
                viewPort.setRenderPath(PATHS[demoPath]);
            } else if ("HalfGI".equals(name)) {
                halfGi = !halfGi;
                viewPort.setHalfResolutionProbeGi(halfGi);
            } else {
                roughCenter = !roughCenter;
                centerMaterial.setFloat("Roughness", roughCenter ? 0.6f : 0.05f);
            }
            System.out.println("Occlusion=" + featureEnabled + " GI=" + giEnabled
                    + " center roughness=" + centerMaterial.getParam("Roughness").getValue()
                    + " path=" + PATHS[demoPath] + " halfGI=" + halfGi);
        }, "Occlusion", "GI", "Roughness", "Path", "HalfGI");
    }

    private void initSmoke() {
        target = new FrameBuffer(SIZE, SIZE, 1);
        target.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.Depth));
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(new Texture2D(SIZE, SIZE,
                Image.Format.RGBA32F)));
        target.setSrgb(false);
        viewPort.setOutputFrameBuffer(target);
        receiver = new Geometry("Uniform front-facing receiver", new Box(0.8f, 0.8f, 0.08f));
        float[] uv2 = new float[receiver.getMesh().getVertexCount() * 2];
        Arrays.fill(uv2, 0.5f);
        receiver.getMesh().setBuffer(VertexBuffer.Type.TexCoord2, 2, uv2);
        receiver.setMobility(Mobility.Dynamic);
        rootNode.attachChild(receiver);
        cam.setLocation(new Vector3f(0f, 0f, 2f));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        add("total-dark-sky", 0, 1);
        add("total-bright-sky", 1, 1);
        add("separated-dark-sky", 2, 1).skyDiffuse = true;
        add("separated-open-sky", 3, 1).skyDiffuse = true;
        add("dark-local", 0, 2);
        add("dark-local-and-sky", 0, 3);
        add("no-binding", -1, 1);
        add("outside", 0, 1).outside = true;
        add("GI-disabled", 0, 1).gi = false;
        add("zero-strength", 0, 1).strength = 0f;
        Case smooth = add("smooth-gold", 0, 1);
        smooth.roughness = 0.05f;
        smooth.metallic = 1f;
        smooth.albedo = new ColorRGBA(1f, 0.65f, 0.15f, 1f);
        add("red-dielectric", 0, 1).albedo = new ColorRGBA(0.7f, 0.01f, 0.01f, 1f);
        add("blue-dielectric", 0, 1).albedo = new ColorRGBA(0.01f, 0.01f, 0.7f, 1f);
        add("direct-only", 0, 0).direct = true;
        add("emission-only", 0, 0).emission = true;
        Case additive = add("environment-direct-emission", 0, 1);
        additive.direct = true;
        additive.emission = true;
        add("half-strength", 0, 1).strength = 0.5f;
        add("bake-bounce-bypass", 0, 1).bakeBounce = true;
        add("static-covered", -1, 1).staticMap = 1;
        add("static-zero-coverage", -1, 1).staticMap = 0;
        add("static-missing-map", -1, 1).staticMap = 2;
        add("local-and-sky-no-binding", -1, 3);
        add("smooth-gate-boundary", 0, 1).roughness = 0.1f;
        add("roughness-transition", 0, 1).roughness = 0.2f;
        add("viewport-only-defaults", 0, 1).defaultsOnly = true;
        add("viewport-overrides-authored-Boolean", 0, 1).authoredBoolean = true;
        addRange("custom-range-below-start", 0.3f, 0.4f, 0.8f);
        addRange("custom-range-at-start", 0.4f, 0.4f, 0.8f);
        addRange("custom-range-midpoint", 0.6f, 0.4f, 0.8f);
        addRange("custom-range-at-end", 0.8f, 0.4f, 0.8f);
        addRange("custom-range-above-end", 0.9f, 0.4f, 0.8f);
        addRange("full-range-midpoint", 0.5f, 0f, 1f);
        add("custom-luminance-quarter", 0, 1).luminance = 0.25f;
        add("custom-luminance-eighth", 0, 1).luminance = 0.5f;
        add("custom-luminance-brighter-GI", 0, 1).luminance = 0.03125f;
        Case roughGold = add("rough-gold", 0, 1);
        roughGold.metallic = 1f;
        roughGold.albedo = new ColorRGBA(1f, 0.65f, 0.15f, 1f);
        add("ambient-occlusion", 0, 1).ao = true;
        ambientOcclusion = staticLightmap(0.25f, 1f);
        List<Case> templates = new ArrayList<>(cases);
        cases.clear();
        List<String> halfCases = Arrays.asList("total-dark-sky", "separated-dark-sky", "separated-open-sky",
                "dark-local-and-sky", "no-binding", "GI-disabled", "half-strength", "static-covered",
                "static-missing-map", "custom-luminance-quarter", "viewport-only-defaults");
        for (RenderPath path : verificationPaths) {
            for (Case template : templates) {
                cases.add(template.copy(path, false));
            }
            if (path != RenderPath.Forward) {
                for (Case template : templates) {
                    if (halfCases.contains(template.name)) {
                        cases.add(template.copy(path, true));
                    }
                }
            }
        }
        if (verificationCases != null) {
            cases.removeIf(value -> !verificationCases.contains(value.name));
            if (cases.isEmpty()) {
                throw new IllegalArgumentException("No verification cases matched " + verificationCases);
            }
        }
        viewPort.setGBufferObserver((batch, surfaces) -> {
            gbufferAttachments = surfaces.getFrameBuffer().getNumColorTargets();
        });
        staticCovered = staticLightmap(0.0625f * FastMath.PI, 1f);
        staticEmpty = staticLightmap(0f, 0f);
    }

    private Texture2D staticLightmap(float irradiance, float coverage) {
        ByteBuffer bytes = BufferUtils.createByteBuffer(16);
        bytes.putFloat(irradiance).putFloat(irradiance).putFloat(irradiance).putFloat(coverage);
        bytes.flip();
        return new Texture2D(new Image(Image.Format.RGBA32F, 1, 1, bytes, ColorSpace.Linear));
    }

    private Case add(String name, int volume, int source) {
        Case result = new Case(name, volume, source);
        cases.add(result);
        return result;
    }

    private void addRange(String name, float roughness, float start, float end) {
        Case value = add(name, 0, 1);
        value.roughness = roughness;
        value.roughnessStart = start;
        value.roughnessEnd = end;
    }

    @Override
    public void simpleUpdate(float tpf) {
        if (!verify || frame % 3 != 0) {
            return;
        }
        int stage = test % 3;
        Case value = cases.get(test / 3);
        if (stage == 0) {
            if ("total-dark-sky".equals(value.name) && !value.halfGi) {
                System.out.println("GI_SPECULAR_PATH_BEGIN path=" + value.path);
            }
            gbufferAttachments = 0;
            for (GiProbeData.Binding binding : bindings) {
                binding.close();
            }
            bindings.clear();
            Material material = material(value.albedo, value.metallic, value.roughness);
            if (!value.defaultsOnly) {
                material.setFloat("GiSpecularOcclusionStrength", value.strength);
                material.setFloat("GiSpecularOcclusionLuminance", value.luminance);
                material.setVector2("GiSpecularOcclusionRoughness", new Vector2f(0.1f, 0.3f));
            }
            if (value.authoredBoolean) {
                // A historical material flag must not override the scene policy.
                material.setBoolean("GiSpecularOcclusion", true);
            }
            if (value.volume >= 0) {
                bindings.add(data.get(value.volume).bind(material,
                        value.outside ? new Vector3f(100f, 100f, 100f) : ORIGIN, 0f));
            }
            material.setBoolean("GiEnabled", value.gi);
            material.setBoolean("GiBakeBounce", value.bakeBounce);
            receiver.setMobility(value.staticMap >= 0 ? Mobility.Static : Mobility.Dynamic);
            if (value.staticMap == 0 || value.staticMap == 1) {
                // Synthetic constant map isolates playback and coverage, not UV baking.
                material.setTexture("GiStaticLightmap", value.staticMap == 1 ? staticCovered : staticEmpty);
            }
            if (value.emission) {
                material.setColor("Emissive", new ColorRGBA(0.03f, 0.06f, 0.09f, 1f));
                material.setFloat("EmissiveIntensity", 1f);
            }
            receiver.setMaterial(material);
            if (value.ao) {
                material.setTexture("LightMap", ambientOcclusion);
                material.setBoolean("LightMapAsAOMap", true);
                material.setFloat("AoStrength", 1f);
            }
            sky.setEnabled((value.source & 1) != 0);
            sky.setDiffuseEnabled(value.skyDiffuse);
            local.setEnabled((value.source & 2) != 0);
            direct.setEnabled(value.direct);
            viewPort.setRenderPath(value.path);
            viewPort.setHalfResolutionProbeGi(value.halfGi);
            viewPort.setGiSpecularOcclusionRoughnessRange(value.roughnessStart, value.roughnessEnd);
            baselineParameters = new ArrayList<>(material.getParams());
        }
        viewPort.setGiSpecularOcclusionEnabled(stage == 1 && recordOff == null);
        Material material = receiver.getMaterial();
        if (material.getParams().size() != baselineParameters.size()) {
            throw new AssertionError(value.name + " viewport switch changed material parameters");
        }
        for (MatParam parameter : baselineParameters) {
            if (material.getParam(parameter.getName()) != parameter) {
                throw new AssertionError(value.name + " changed baseline parameter " + parameter.getName());
            }
        }
    }

    @Override
    public void simpleRender(RenderManager manager) {
        if (!verify || frame++ % 3 != 2) {
            return;
        }
        ByteBuffer bytes = BufferUtils.createByteBuffer(SIZE * SIZE * 16);
        renderer.readFrameBufferWithFormat(target, bytes, Image.Format.RGBA32F);
        float[] pixels = new float[SIZE * SIZE * 4];
        bytes.asFloatBuffer().get(pixels);
        snapshots[test % 3] = pixels;
        Case value = cases.get(test / 3);
        int stage = test % 3;
        attachments[stage] = gbufferAttachments;
        FrameGraph graph = manager.getViewPortFrameGraph(viewPort);
        FrameGraph.PoolStats pool = graph.getPoolStats();
        pooledTargets[stage] = pool.transientAllocations;
        persistentTargets[stage] = pool.persistentAllocations;
        executedPasses.add(new ArrayList<>(graph.getExecutedPasses()));
        if (value.path != RenderPath.Forward) {
            com.jme3.renderer.pipeline.OpaquePipeline selected = manager.getPipeline(viewPort);
            while (selected instanceof GpuScenePipeline) {
                selected = ((GpuScenePipeline) selected).getShadingPipeline();
            }
            if (selected instanceof TiledDeferredProcessor) {
                selected = ((TiledDeferredProcessor) selected).getPipeline();
            }
            if (!(selected instanceof DeferredPipeline)) {
                throw new AssertionError(value.id() + " unexpected pipeline="
                        + manager.getPipeline(viewPort).getClass().getName() + " delegate="
                        + selected.getClass().getName() + " viewport=" + viewPort.getRenderPath()
                        + " manager=" + manager.getRenderPath());
            }
            DeferredPipeline deferred = (DeferredPipeline) selected;
            if (deferred.getActivePath() != value.path || deferred.getDeferredGeometryCount() != 1
                    || deferred.getForwardGeometryCount() != 0) {
                throw new AssertionError(value.id() + " unexpected rendering route: "
                        + deferred.getActivePath() + " deferred=" + deferred.getDeferredGeometryCount()
                        + " forward=" + deferred.getForwardGeometryCount() + " " + deferred.getFallbackReason());
            }
        }
        if (stage == 0) {
            offBaseline(value, pixels);
        }
        if (test % 3 == 2) {
            checkCase(value);
        }
        test++;
        if (test == cases.size() * 3) {
            compareCases();
            System.out.println("GI_SPECULAR_OCCLUSION_PASS cases=" + cases.size()
                    + " format=RGBA32F paths=" + verificationPaths + " recordOff=" + (recordOff != null));
            stop();
        }
    }

    private void checkCase(Case value) {
        float maximumUnchangedDifference = 0f;
        for (int i = 0; i < snapshots[0].length; i++) {
            near(value.id() + " restore pixel " + i, snapshots[0][i], snapshots[2][i], 0f);
            if (!Float.isFinite(snapshots[1][i])) {
                throw new AssertionError(value.id() + " enabled pixel is not finite: " + i);
            }
        }
        for (int stage = 1; stage < 3; stage++) {
            if (attachments[stage] != attachments[0] || pooledTargets[stage] != pooledTargets[0]
                    || persistentTargets[stage] != persistentTargets[0]
                    || !executedPasses.get(stage).equals(executedPasses.get(0))) {
                throw new AssertionError(value.id() + " toggle changed GBuffer attachments, targets or executed passes");
            }
        }
        if (value.halfGi && value.volume >= 0 && value.gi && (value.source & 2) == 0) {
            boolean evaluatedHalf = false;
            for (String pass : executedPasses.get(0)) {
                evaluatedHalf |= pass.contains("GI/HalfEvaluate");
            }
            if (!evaluatedHalf) {
                throw new AssertionError(value.id() + " half GI was requested but not executed");
            }
        }
        float off = center(snapshots[0], 0);
        float on = center(snapshots[1], 0);
        boolean attenuated = value.volume == 0 || value.volume == 2 || value.staticMap == 1;
        attenuated &= value.gi && !value.outside && value.strength > 0f
                && value.roughness > value.roughnessStart && value.source != 0 && !value.bakeBounce
                && value.luminance > 0.0625f;
        if (recordOff != null) {
            for (int i = 0; i < snapshots[0].length; i++) {
                near(value.id() + " record-off pixel " + i, snapshots[0][i], snapshots[1][i], 0f);
            }
        } else if (attenuated) {
            if (off - on < (value.ao ? off * 0.2f : 0.005f)) {
                throw new AssertionError(value.id() + " missing attenuation: " + off + " -> " + on);
            }
        } else {
            for (int i = 0; i < snapshots[0].length; i++) {
                near(value.id() + " unchanged pixel " + i, snapshots[0][i], snapshots[1][i],
                        pixelTolerance(value.path, snapshots[0][i], snapshots[1][i]));
                maximumUnchangedDifference = Math.max(maximumUnchangedDifference,
                        Math.abs(snapshots[0][i] - snapshots[1][i]));
            }
        }
        float[] result = new float[6];
        for (int channel = 0; channel < 3; channel++) {
            result[channel] = center(snapshots[0], channel);
            result[channel + 3] = center(snapshots[1], channel);
        }
        results.put(value.id(), result);
        writeResults(value, result, maximumUnchangedDifference);
        if (recordOff != null) {
            // Legacy recording deliberately never enables the new shader variant.
        } else if ("total-dark-sky".equals(value.name) || "rough-gold".equals(value.name)
                || "ambient-occlusion".equals(value.name)) {
            near("E/pi threshold half response", 0.5f, on / off, 0.025f);
        } else if ("half-strength".equals(value.name) || "roughness-transition".equals(value.name)) {
            near(value.name + " interpolation", 0.75f, on / off, 0.025f);
        } else if ("static-covered".equals(value.name)) {
            near("Static E/pi threshold half response", 0.5f, on / off, 0.025f);
        } else if ("custom-range-midpoint".equals(value.name) || "full-range-midpoint".equals(value.name)) {
            near(value.name + " half roughness weight", 0.75f, on / off, 0.025f);
        } else if ("custom-range-at-end".equals(value.name) || "custom-range-above-end".equals(value.name)) {
            near(value.name + " full roughness weight", 0.5f, on / off, 0.025f);
        } else if ("custom-luminance-quarter".equals(value.name)) {
            near(value.id() + " smooth luminance response", 0.15625f, on / off, 0.01f);
        } else if ("custom-luminance-eighth".equals(value.name)) {
            near(value.id() + " smooth luminance response", 0.04296875f, on / off, 0.01f);
        }
        System.out.println("GI_SPECULAR_CASE " + value.id() + " off=" + off + " on=" + on
                + " attachments=" + attachments[0] + " targets=" + pooledTargets[0]
                + " unchangedMax=" + maximumUnchangedDifference);
        snapshots = new float[3][];
        executedPasses.clear();
    }

    private static float pixelTolerance(RenderPath path, float expected, float actual) {
        if (path == RenderPath.Forward) {
            return 0.00001f;
        }
        // RGBA16F step is 2^(exponent-10), with 2^-24 subnormal spacing.
        float magnitude = Math.max(Math.abs(expected), Math.abs(actual));
        int exponent = Math.max(-14, Math.getExponent(magnitude));
        return Math.scalb(1f, exponent - 10) + 0.0000002f;
    }

    private void writeResults(Case value, float[] result, float maximumUnchangedDifference) {
        if (resultDirectory == null) {
            return;
        }
        try {
            Files.createDirectories(resultDirectory);
            String[] stages = {"off", "on", "restored"};
            for (int stage = 0; stage < stages.length; stage++) {
                ByteBuffer bytes = ByteBuffer.allocate(snapshots[stage].length * Float.BYTES).order(ByteOrder.LITTLE_ENDIAN);
                bytes.asFloatBuffer().put(snapshots[stage]);
                Files.write(resultDirectory.resolve(value.id() + "-" + stages[stage] + ".rgba32f"), bytes.array());
            }
            String json = "{\"id\":\"" + value.id() + "\",\"path\":\"" + value.path
                    + "\",\"halfGI\":" + value.halfGi + ",\"centerOffOn\":" + Arrays.toString(result)
                    + ",\"attachments\":" + Arrays.toString(attachments)
                    + ",\"pooledTargets\":" + Arrays.toString(pooledTargets)
                    + ",\"maximumUnchangedDifference\":" + maximumUnchangedDifference + "}";
            Files.writeString(resultDirectory.resolve(value.id() + ".json"), json);
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot write " + value.id() + " result", failure);
        }
    }

    private void offBaseline(Case value, float[] pixels) {
        try {
            String file = value.id() + ".rgba32f";
            if (recordOff != null) {
                Files.createDirectories(recordOff);
                ByteBuffer encoded = ByteBuffer.allocate(pixels.length * Float.BYTES).order(ByteOrder.LITTLE_ENDIAN);
                encoded.asFloatBuffer().put(pixels);
                Files.write(recordOff.resolve(file), encoded.array());
            }
            if (compareOff != null) {
                byte[] encoded = Files.readAllBytes(compareOff.resolve(file));
                if (encoded.length != pixels.length * Float.BYTES) {
                    throw new AssertionError(value.id() + " legacy baseline has an unexpected size");
                }
                java.nio.FloatBuffer expected = ByteBuffer.wrap(encoded).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
                for (int index = 0; index < pixels.length; index++) {
                    near(value.id() + " legacy-off pixel " + index, expected.get(), pixels[index], 0f);
                }
            }
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot read/write " + value.id() + " legacy baseline", failure);
        }
    }

    private float center(float[] pixels, int channel) {
        float sum = 0f;
        for (int y = 30; y <= 33; y++) {
            for (int x = 30; x <= 33; x++) {
                sum += pixels[(y * SIZE + x) * 4 + channel];
            }
        }
        return sum / 16f;
    }

    private void compareCases() {
        if (verificationCases != null) {
            return;
        }
        for (RenderPath path : verificationPaths) {
            float[] dark = result(path, "total-dark-sky");
            float[] separated = result(path, "separated-dark-sky");
            float[] red = result(path, "red-dielectric");
            float[] blue = result(path, "blue-dielectric");
            float[] additive = result(path, "environment-direct-emission");
            for (int channel = 0; channel < 3; channel++) {
                near(path + " total/separated dark response", dark[channel + 3], separated[channel + 3],
                        pixelTolerance(path, dark[channel + 3], separated[channel + 3]));
                near(path + " albedo-independent attenuation", red[channel] - red[channel + 3],
                        blue[channel] - blue[channel + 3], path == RenderPath.Forward ? 0.00001f
                                : pixelTolerance(path, red[channel], red[channel + 3])
                                + pixelTolerance(path, blue[channel], blue[channel + 3]));
                near(path + " direct/emission retain additive energy", dark[channel] - dark[channel + 3],
                        additive[channel] - additive[channel + 3], path == RenderPath.Forward ? 0.00001f
                                : pixelTolerance(path, dark[channel], dark[channel + 3])
                                + pixelTolerance(path, additive[channel], additive[channel + 3]));
            }
        }
    }

    private float[] result(RenderPath path, String name) {
        return results.get(path + "-fullGI-" + name);
    }

    private static void near(String label, float expected, float actual, float tolerance) {
        if (!Float.isFinite(actual) || Math.abs(expected - actual) > tolerance) {
            throw new AssertionError(label + ": expected=" + expected + " actual=" + actual);
        }
    }

    @Override
    public void destroy() {
        for (GiProbeData.Binding binding : bindings) {
            binding.close();
        }
        for (GiProbeData value : data) {
            value.dispose();
        }
        if (environment != null) {
            environment.getImage().dispose();
        }
        if (target != null) {
            target.dispose();
        }
        if (staticCovered != null) {
            staticCovered.getImage().dispose();
            staticEmpty.getImage().dispose();
        }
        if (ambientOcclusion != null) {
            ambientOcclusion.getImage().dispose();
        }
        super.destroy();
    }

    @Override
    public void handleError(String message, Throwable error) {
        error.printStackTrace();
        System.exit(1);
    }
}
