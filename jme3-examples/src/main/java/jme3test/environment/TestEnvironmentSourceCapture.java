/* Copyright (c) 2026 jMonkeyEngine. All rights reserved. */
package jme3test.environment;

import com.jme3.app.SimpleApplication;
import com.jme3.environment.EnvironmentCamera;
import com.jme3.environment.EnvironmentLightControl;
import com.jme3.environment.baker.IBLGLEnvBakerLight;
import com.jme3.environment.generation.JobProgressAdapter;
import com.jme3.environment.gi.GiProbeData;
import com.jme3.environment.gi.GiProbeVolume;
import com.jme3.environment.gi.GiSceneBaker;
import com.jme3.environment.sky.AtmosphereSettings;
import com.jme3.environment.sky.SkySettings;
import com.jme3.input.KeyInput;
import com.jme3.input.controls.ActionListener;
import com.jme3.input.controls.KeyTrigger;
import com.jme3.light.EnvironmentLight;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.RenderPath;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mobility;
import com.jme3.scene.Spatial;
import com.jme3.scene.shape.Box;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.texture.TextureCubeMap;
import com.jme3.util.BufferUtils;
import com.jme3.util.SkyFactory;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * Independent visible sky and lighting-source capture example. The visible sky
 * remains blue while a custom red environment lights a gray receiver. Entry
 * point: {@code jme3test.environment.TestEnvironmentSourceCapture}. Keys 1/2/3
 * select Custom/Off/FollowSky; F1/F2 select Forward/Deferred. GL3 and float color
 * targets are required by HDR environment and GI capture. The six color cases
 * require no atmosphere work. Verification then exercises a separate physical
 * environment while retaining the blue visible sky; SDF DDGI is not used.
 *
 * <p>Automated command: {@code ./gradlew :jme3-examples:environmentSourceCaptureSmoke}.
 * For raw artifacts, run this class with {@code --verify --results
 * build/sky-system-check/capture-results}. It checks all six GenericEnvBaker
 * faces, EnvironmentCamera background and gray-receiver samples, GI irradiance
 * around the receiver, and Forward/Deferred parity for each source selection.
 * Main background pixels must remain blue. Private captures may not mutate its
 * material or replace its controls. Raw RGBA32F artifacts are linear HDR; this
 * correctness diagnostic does not measure Windows presentation performance.
 * The fixture explicitly uses unit environment intensity for pixel comparisons;
 * ordinary EnvironmentLight instances default to 0.05.</p>
 * <pre>{@code
 * // 第一步：创建蓝色背景及其配对环境光，挂入普通场景。
 * SkySettings background = new SkySettings();
 * background.setColor(ColorRGBA.Blue);
 * Spatial sky = SkyFactory.createSky(assetManager, background, true);
 * rootNode.attachChild(sky);
 * EnvironmentLightControl control = sky.getControl(EnvironmentLightControl.class);
 * // 第二步：选择独立红色照明源；主画面天空仍然为蓝色。
 * SkySettings lighting = new SkySettings();
 * lighting.setColor(ColorRGBA.Red);
 * control.getLight().setCustomSource(lighting);
 * control.getLight().setSourceMode(EnvironmentLight.SourceMode.Custom);
 * // 第三步：等待 control.isCapturePending()==false 后，再烘焙 GI 或反射。
 * // 第四步：Off 保留组件；FollowSky 恢复背景设置作为照明来源。
 * control.getLight().setSourceMode(EnvironmentLight.SourceMode.Off);
 * control.getLight().setSourceMode(EnvironmentLight.SourceMode.FollowSky);
 * }</pre>
 * Apply edits on the render thread before geometric updates. Captured maps keep
 * the original owner; close bakers, GI data and temporary viewports after use.
 * Changing an environment does not automatically rebake existing static GI.
 */
public final class TestEnvironmentSourceCapture extends SimpleApplication {
    private static final int SIZE = 64;
    private static final int FACE_SIZE = 16;
    private static final EnvironmentLight.SourceMode[] MODES = {
        EnvironmentLight.SourceMode.Custom, EnvironmentLight.SourceMode.Off,
        EnvironmentLight.SourceMode.FollowSky
    };
    private static final RenderPath[] PATHS = {RenderPath.Forward, RenderPath.Deferred};
    private final boolean verify;
    private EnvironmentLightControl environment;
    private EnvironmentCamera cameraCapture;
    private FrameBuffer target;
    private ByteBuffer pixels;
    private Path results;
    private int currentCase;
    private int frames;
    private int stage;
    private boolean physicalCheck;
    private boolean physicalPendingSeen;
    private int physicalPath;
    private int physicalReadyFrames;
    private Vector3f physicalReference;
    private float[] physicalGiReference;
    private float[][] snapshot;
    private final Vector3f[] receiverReferences = new Vector3f[MODES.length];
    private final Vector3f[] cameraReferences = new Vector3f[MODES.length];
    private final float[][] giReferences = new float[MODES.length][];

    public TestEnvironmentSourceCapture() {
        this(false);
    }

    private TestEnvironmentSourceCapture(boolean verify) {
        this.verify = verify;
    }

    public static void main(String[] arguments) {
        boolean verify = Arrays.asList(arguments).contains("--verify");
        TestEnvironmentSourceCapture app = new TestEnvironmentSourceCapture(verify);
        for (int index = 0; index < arguments.length; index++) {
            if (arguments[index].equals("--results")) {
                app.results = Path.of(arguments[++index]);
            }
        }
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL33);
        settings.setAudioRenderer(null);
        settings.setGammaCorrection(false);
        settings.setVSync(false);
        settings.setFrameRate(verify ? -1 : 60);
        settings.setResolution(verify ? SIZE : 960, verify ? SIZE : 640);
        settings.setTitle("Environment source: 1 Custom red / 2 Off / 3 Follow blue / F1 Forward / F2 Deferred");
        app.setSettings(settings);
        app.setShowSettings(false);
        if (verify) {
            Thread watchdog = new Thread(() -> {
                try {
                    Thread.sleep(120000);
                    System.err.println("ENVIRONMENT_SOURCE_CAPTURE_TIMEOUT");
                    System.exit(1);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                }
            }, "Environment source capture watchdog");
            watchdog.setDaemon(true);
            watchdog.start();
        }
        app.start(verify ? JmeContext.Type.OffscreenSurface : JmeContext.Type.Display);
    }

    @Override
    public void handleError(String message, Throwable failure) {
        if (verify) {
            System.err.println(message);
            failure.printStackTrace();
            System.exit(1);
        }
        super.handleError(message, failure);
    }

    @Override
    public void simpleInitApp() {
        setDisplayFps(false);
        setDisplayStatView(false);
        flyCam.setEnabled(!verify);
        cam.setLocation(new Vector3f(0, 0, 4));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        cam.setFrustumPerspective(60, cam.getWidth() / (float) cam.getHeight(), 0.1f, 30f);
        viewPort.setRenderPath(RenderPath.Inherit);
        SkySettings visible = new SkySettings();
        visible.setColor(ColorRGBA.Blue);
        Spatial sky = SkyFactory.createSky(assetManager, visible, true);
        environment = sky.getControl(EnvironmentLightControl.class);
        environment.setResolution(FACE_SIZE);
        environment.getLight().setIntensity(1f);
        SkySettings custom = new SkySettings();
        custom.setColor(ColorRGBA.Red);
        environment.getLight().setCustomSource(custom);
        rootNode.attachChild(sky);

        Geometry receiver = new Geometry("Gray receiver", new Box(1, 1, 0.1f));
        receiver.setMobility(Mobility.Dynamic);
        Material material = new Material(assetManager, "Common/MatDefs/Light/Lighting.j3md");
        material.setBoolean("UseMaterialColors", true);
        material.setColor("Diffuse", new ColorRGBA(0.5f, 0.5f, 0.5f, 1));
        material.setColor("Specular", ColorRGBA.Black);
        receiver.setMaterial(material);
        rootNode.attachChild(receiver);

        cameraCapture = new EnvironmentCamera(FACE_SIZE, cam.getLocation(), Image.Format.RGBA32F);
        stateManager.attach(cameraCapture);
        if (verify) {
            target = new FrameBuffer(SIZE, SIZE, 1);
            target.setSrgb(false);
            target.addColorTexture(new Texture2D(SIZE, SIZE, Image.Format.RGBA32F));
            target.setDepthTexture(new Texture2D(SIZE, SIZE, Image.Format.Depth24));
            viewPort.setOutputFrameBuffer(target);
            pixels = BufferUtils.createByteBuffer(SIZE * SIZE * 16);
        } else {
            for (int index = 0; index < MODES.length; index++) {
                final int mode = index;
                inputManager.addMapping("Environment" + index, new KeyTrigger(KeyInput.KEY_1 + index));
                inputManager.addListener((ActionListener) (name, pressed, tpf) -> {
                    if (pressed) {
                        environment.getLight().setSourceMode(MODES[mode]);
                    }
                }, "Environment" + index);
            }
            inputManager.addMapping("Forward", new KeyTrigger(KeyInput.KEY_F1));
            inputManager.addMapping("Deferred", new KeyTrigger(KeyInput.KEY_F2));
            inputManager.addListener((ActionListener) (name, pressed, tpf) -> {
                if (pressed) {
                    renderManager.setRenderPath(name.equals("Forward") ? RenderPath.Forward : RenderPath.Deferred);
                }
            }, "Forward", "Deferred");
        }
        selectCase();
    }

    private void selectCase() {
        int mode = currentCase / PATHS.length;
        int path = currentCase % PATHS.length;
        environment.getLight().setSourceMode(MODES[mode]);
        renderManager.setRenderPath(PATHS[path]);
        frames = 0;
        stage = 0;
        snapshot = null;
    }

    @Override
    public void simpleRender(RenderManager manager) {
        if (!verify) {
            return;
        }
        if (physicalCheck) {
            verifyPhysical();
            return;
        }
        if (++frames < 5) {
            return;
        }
        int mode = currentCase / PATHS.length;
        int path = currentCase % PATHS.length;
        if (MODES[mode] != EnvironmentLight.SourceMode.Off
                && (environment.isCapturePending() || !environment.getLight().isReady())) {
            return;
        }
        Vector3f expected = MODES[mode] == EnvironmentLight.SourceMode.Custom ? new Vector3f(1, 0, 0)
                : MODES[mode] == EnvironmentLight.SourceMode.FollowSky ? new Vector3f(0, 0, 1) : new Vector3f();
        if (stage == 0) {
            pixels.clear();
            renderer.readFrameBufferWithFormat(target, pixels, Image.Format.RGBA32F);
            float[] main = new float[SIZE * SIZE * 4];
            pixels.order(ByteOrder.nativeOrder()).asFloatBuffer().get(main);
            near(sample(main, SIZE, 2, 2), new Vector3f(0, 0, 1), 0.00001f, "visible sky");
            Vector3f gray = sample(main, SIZE, SIZE / 2, SIZE / 2);
            tint(gray, expected, "main gray receiver");
            if (path == 0) {
                receiverReferences[mode] = gray.clone();
            } else {
                near(gray, receiverReferences[mode], 0.001f, "Forward/Deferred gray receiver");
            }
            save("case-" + currentCase + "-main.rgba32f", main);
            captureGeneric(expected);
            var graph = renderManager.getViewPortFrameGraph(viewPort);
            if (graph != null && graph.getExecutionOrder().toString().contains("Atmosphere")) {
                throw new AssertionError("Ordinary color sources unexpectedly scheduled atmosphere work");
            }
            cameraCapture.snapshot(rootNode, new JobProgressAdapter<TextureCubeMap>() {
                @Override
                public void done(TextureCubeMap map) {
                    snapshot = copyFaces(map);
                }
            });
            stage = 1;
            return;
        }
        if (snapshot == null) {
            return;
        }
        for (int face = 0; face < 6; face++) {
            near(sample(snapshot[face], FACE_SIZE, 1, 1), expected, 0.00001f, "EnvironmentCamera background");
            save("case-" + currentCase + "-camera-" + face + ".rgba32f", snapshot[face]);
        }
        Vector3f capturedGray = sample(snapshot[5], FACE_SIZE, FACE_SIZE / 2, FACE_SIZE / 2);
        tint(capturedGray, expected, "EnvironmentCamera gray receiver");
        if (path == 0) {
            cameraReferences[mode] = capturedGray.clone();
        } else {
            near(capturedGray, cameraReferences[mode], 0.001f, "Forward/Deferred camera receiver");
        }
        float[] irradiance = bakeGi(expected);
        if (path == 0) {
            giReferences[mode] = irradiance;
        } else {
            arraysNear(irradiance, giReferences[mode], 0.00001f, "Forward/Deferred GI capture");
        }
        save("case-" + currentCase + "-gi.float32", irradiance);
        System.out.println("ENVIRONMENT_SOURCE_CASE mode=" + MODES[mode] + " path=" + PATHS[path]
                + " main=" + receiverReferences[mode] + " camera=" + capturedGray);
        currentCase++;
        if (currentCase == MODES.length * PATHS.length) {
            startPhysical();
        } else {
            selectCase();
        }
    }

    private void startPhysical() {
        physicalCheck = true;
        physicalPath = 0;
        physicalReadyFrames = 0;
        cam.resize(80, 48, true);
        cam.setFrustumPerspective(60, 80f / 48f, 0.1f, 30f);
        renderer.deleteFrameBuffer(target);
        target = new FrameBuffer(80, 48, 1);
        target.setSrgb(false);
        target.addColorTexture(new Texture2D(80, 48, Image.Format.RGBA32F));
        target.setDepthTexture(new Texture2D(80, 48, Image.Format.Depth24));
        viewPort.setOutputFrameBuffer(target);
        pixels = BufferUtils.createByteBuffer(80 * 48 * 16);
        SkySettings source = new SkySettings();
        source.setMode(SkySettings.Mode.PhysicalAtmosphere);
        source.setSunMode(SkySettings.SunMode.Manual);
        AtmosphereSettings air = source.getAtmosphere();
        air.setSunAnglesDegrees(20, 35);
        air.setTransmittanceWidth(64);
        air.setTransmittanceHeight(16);
        air.setMultiScatteringSize(8);
        air.setMultiScatteringSamples(8);
        air.setSkyViewWidth(80);
        air.setSkyViewHeight(48);
        air.setAerialPerspectiveSize(8);
        environment.getLight().setCustomSource(source);
        environment.getLight().setSourceMode(EnvironmentLight.SourceMode.Custom);
        environment.requestRebake();
        renderManager.setRenderPath(PATHS[physicalPath]);
    }

    private void verifyPhysical() {
        pixels.clear();
        renderer.readFrameBufferWithFormat(target, pixels, Image.Format.RGBA32F);
        float[] main = new float[80 * 48 * 4];
        pixels.order(ByteOrder.nativeOrder()).asFloatBuffer().get(main);
        // This pixel lies outside the 8x8 optical warmup viewport. Its blue
        // background verifies that nested capture restores the owner viewport.
        near(sample(main, 80, 76, 44), new Vector3f(0, 0, 1), 0.00001f,
                "physical environment retains full visible viewport");
        if (environment.isCapturePending() || !environment.getLight().isReady()) {
            physicalPendingSeen = true;
            physicalReadyFrames = 0;
            return;
        }
        if (++physicalReadyFrames < 5) {
            return;
        }
        Vector3f gray = sample(main, 80, 40, 24);
        if (!Vector3f.isValidVector(gray) || gray.x + gray.y + gray.z < 0.01f) {
            throw new AssertionError("Physical environment did not light the gray receiver: " + gray);
        }
        near(sample(main, 80, 46, 27), gray, 0.005f,
                "physical receiver outside warmup viewport");
        if (physicalPath == 0) {
            physicalReference = gray.clone();
        } else {
            near(gray, physicalReference, 0.005f, "physical Forward/Deferred receiver");
        }
        save("physical-" + PATHS[physicalPath] + "-80x48.rgba32f", main);
        capturePhysicalGeneric();
        float[] irradiance = bakeGi(null);
        if (physicalPath == 0) {
            physicalGiReference = irradiance;
        } else {
            arraysNear(irradiance, physicalGiReference, 0.00001f, "physical Forward/Deferred GI capture");
        }
        save("physical-" + PATHS[physicalPath] + "-gi.float32", irradiance);
        System.out.println("ENVIRONMENT_SOURCE_PHYSICAL path=" + PATHS[physicalPath]
                + " pendingSeen=" + physicalPendingSeen + " gray=" + gray);
        physicalPath++;
        if (physicalPath < PATHS.length) {
            physicalReadyFrames = 0;
            renderManager.setRenderPath(PATHS[physicalPath]);
            return;
        }
        if (!physicalPendingSeen) {
            throw new AssertionError("Physical environment readiness gate was not exercised");
        }
        System.out.println("ENVIRONMENT_SOURCE_CAPTURE_PASS cases=" + currentCase
                + " genericFaces=36 physicalCases=2");
        stop();
    }

    private void capturePhysicalGeneric() {
        IBLGLEnvBakerLight baker = new IBLGLEnvBakerLight(renderManager, assetManager,
                Image.Format.RGBA32F, Image.Format.Depth, FACE_SIZE, FACE_SIZE);
        try {
            baker.setTexturePulling(true);
            // Five settled frames have removed the environment warmup viewport.
            // These new private views must reuse completed optics immediately.
            baker.bakeEnvironment(rootNode, cam.getLocation(), 0.1f, 30f, geometry -> false);
            float[][] faces = copyFaces(baker.getEnvMap());
            float total = 0f;
            for (int face = 0; face < faces.length; face++) {
                for (int pixel = 0; pixel < FACE_SIZE * FACE_SIZE; pixel++) {
                    Vector3f value = sample(faces[face], FACE_SIZE, pixel % FACE_SIZE, pixel / FACE_SIZE);
                    if (!Vector3f.isValidVector(value)) {
                        throw new AssertionError("Nonfinite physical reflection capture");
                    }
                    total += value.x + value.y + value.z;
                }
                save("physical-" + PATHS[physicalPath] + "-generic-" + face + ".rgba32f", faces[face]);
            }
            if (total <= 1f) {
                throw new AssertionError("Physical reflection capture is black");
            }
        } finally {
            baker.clean();
            baker.getEnvMap().getImage().dispose();
            baker.getSpecularIBL().getImage().dispose();
        }
    }

    private void captureGeneric(Vector3f expected) {
        IBLGLEnvBakerLight baker = new IBLGLEnvBakerLight(renderManager, assetManager,
                Image.Format.RGBA32F, Image.Format.Depth, FACE_SIZE, FACE_SIZE);
        try {
            baker.setTexturePulling(true);
            // Exclude every original draw; the independently owned background
            // must still render, bypassing this scene-only geometry filter.
            baker.bakeEnvironment(rootNode, cam.getLocation(), 0.1f, 30f, geometry -> false);
            float[][] faces = copyFaces(baker.getEnvMap());
            for (int face = 0; face < faces.length; face++) {
                for (int pixel = 0; pixel < FACE_SIZE * FACE_SIZE; pixel++) {
                    near(sample(faces[face], FACE_SIZE, pixel % FACE_SIZE, pixel / FACE_SIZE),
                            expected, 0.00001f, "GenericEnvBaker face " + face);
                }
                save("case-" + currentCase + "-generic-" + face + ".rgba32f", faces[face]);
            }
        } finally {
            baker.clean();
            baker.getEnvMap().getImage().dispose();
            baker.getSpecularIBL().getImage().dispose();
        }
    }

    private float[] bakeGi(Vector3f expected) {
        GiProbeVolume volume = new GiProbeVolume();
        volume.configure(new Vector3f(4, 4, 4), 2, 2, 2);
        volume.setLocalTranslation(-2, -2, -2);
        volume.updateGeometricState();
        GiSceneBaker.Settings quality = new GiSceneBaker.Settings();
        quality.assetManager = assetManager;
        quality.captureSize = 16;
        quality.radianceSamples = 128;
        quality.visibilityResolution = 4;
        quality.visibilitySamples = 8;
        quality.classifyProbes = false;
        quality.captureShadows = false;
        quality.captureSkyOcclusion = false;
        quality.compactStorage = false;
        quality.separateSky = false;
        Vector3f[] normals = {Vector3f.UNIT_X, Vector3f.UNIT_Y, Vector3f.UNIT_Z,
            Vector3f.UNIT_X.negate(), Vector3f.UNIT_Y.negate(), Vector3f.UNIT_Z.negate()};
        GiProbeData data = GiSceneBaker.bake(renderManager, rootNode, volume, quality,
                view -> { }, () -> false, count -> { });
        try {
            float[] values = new float[data.getGrid().getProbeCount() * normals.length * 3];
            int cursor = 0;
            Vector3f value = new Vector3f();
            for (int probe = 0; probe < data.getGrid().getProbeCount(); probe++) {
                for (Vector3f normal : normals) {
                    data.evaluateProbeIrradiance(probe, normal, value);
                    if (expected != null) {
                        tint(value, expected, "GI gray-receiver scene irradiance");
                    } else if (!Vector3f.isValidVector(value) || value.x + value.y + value.z <= 0.01f) {
                        throw new AssertionError("Physical GI capture is black or nonfinite: " + value);
                    }
                    values[cursor++] = value.x;
                    values[cursor++] = value.y;
                    values[cursor++] = value.z;
                }
            }
            return values;
        } finally {
            data.dispose();
        }
    }

    private static float[][] copyFaces(TextureCubeMap map) {
        float[][] values = new float[6][FACE_SIZE * FACE_SIZE * 4];
        for (int face = 0; face < 6; face++) {
            ByteBuffer source = map.getImage().getData(face).duplicate().order(ByteOrder.nativeOrder());
            source.position(0);
            source.asFloatBuffer().get(values[face]);
        }
        return values;
    }

    private static Vector3f sample(float[] pixels, int width, int x, int y) {
        int index = (y * width + x) * 4;
        return new Vector3f(pixels[index], pixels[index + 1], pixels[index + 2]);
    }

    private static void near(Vector3f actual, Vector3f expected, float tolerance, String label) {
        if (!Vector3f.isValidVector(actual) || Math.abs(actual.x - expected.x) > tolerance
                || Math.abs(actual.y - expected.y) > tolerance || Math.abs(actual.z - expected.z) > tolerance) {
            throw new AssertionError(label + ": " + actual + " expected " + expected);
        }
    }

    private static void tint(Vector3f actual, Vector3f expected, String label) {
        if (!Vector3f.isValidVector(actual)) {
            throw new AssertionError(label + " is nonfinite: " + actual);
        }
        float[] value = {actual.x, actual.y, actual.z};
        float[] source = {expected.x, expected.y, expected.z};
        for (int channel = 0; channel < 3; channel++) {
            if (source[channel] == 0f && Math.abs(value[channel]) > 0.00001f
                    || source[channel] != 0f && value[channel] <= 0.02f) {
                throw new AssertionError(label + ": " + actual + " expected source " + expected);
            }
        }
    }

    private static void arraysNear(float[] actual, float[] expected, float tolerance, String label) {
        if (actual.length != expected.length) {
            throw new AssertionError(label + " size mismatch");
        }
        for (int index = 0; index < actual.length; index++) {
            if (!Float.isFinite(actual[index]) || Math.abs(actual[index] - expected[index]) > tolerance) {
                throw new AssertionError(label + " differs at " + index + ": " + actual[index] + " / " + expected[index]);
            }
        }
    }

    private void save(String name, float[] values) {
        if (results == null) {
            return;
        }
        try {
            Files.createDirectories(results);
            ByteBuffer bytes = ByteBuffer.allocate(values.length * 4).order(ByteOrder.LITTLE_ENDIAN);
            bytes.asFloatBuffer().put(values);
            Files.write(results.resolve(name), bytes.array());
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot save environment source diagnostics", failure);
        }
    }
}
