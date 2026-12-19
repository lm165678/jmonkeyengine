/* Copyright (c) 2026 jMonkeyEngine. All rights reserved. */
package jme3test.environment;

import com.jme3.app.SimpleApplication;
import com.jme3.environment.EnvironmentLightControl;
import com.jme3.environment.sky.SkyControl;
import com.jme3.environment.sky.SkySettings;
import com.jme3.input.KeyInput;
import com.jme3.input.controls.ActionListener;
import com.jme3.input.controls.KeyTrigger;
import com.jme3.light.DirectionalLight;
import com.jme3.material.Material;
import com.jme3.math.*;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.RenderPath;
import com.jme3.scene.Geometry;
import com.jme3.scene.Spatial;
import com.jme3.scene.shape.Box;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.*;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import com.jme3.util.SkyFactory;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.*;
import java.util.Arrays;

/**
 * Four sky sources using ordinary scene attachment and the viewport FrameGraph.
 * Entry point: {@code jme3test.environment.TestSkyModels}. Keys 1/2/3/4 select
 * color/HDR texture/analytic/physical; arrows rotate the existing directional sun;
 * M toggles manual versus automatic sun binding. No atmosphere control adds lights.
 * Run {@code java jme3test.environment.TestSkyModels --live-ibl --verify}
 * on the examples classpath for a Vulkan compute and async readback smoke test.
 * Omit --verify to rotate the linked light interactively. Live IBL is automatic
 * for linked moving suns on capable renderers. Use -Djme.sky.liveIbl=false
 * before startup to restore synchronous baking.
 * The physical path requires Vulkan or GL3 with filtered FP16 targets, otherwise it reports
 * and uses the analytic model. Global optical tables are generated asynchronously;
 * the analytic background remains visible while those tables are pending.
 * Lengths are scene units, with 1000 units per km by default. The distant unshaded
 * block demonstrates depth-dependent colored aerial perspective in linear HDR.
 * <p>Automated command: {@code ./gradlew :jme3-examples:skyModelsSmoke}.
 * Direct invocation accepts {@code --verify [--results directory]}; it reads raw
 * RGBA32F data, checks finite pixels, source switching, solar response and exact
 * color restoration, and writes all phases when a result directory is specified.
 * Capture and rendering diagnostics do not measure Windows presentation overhead.
 * <pre>{@code
 * // 第一步：创建场景天空；false 只创建背景，不创建环境灯。
 * SkySettings settings = new SkySettings();
 * settings.setMode(SkySettings.Mode.Procedural);
 * Spatial sky = SkyFactory.createSky(assetManager, settings, false);
 * rootNode.attachChild(sky);
 * // 第二步：默认 Automatic 跟随同作用域已启用的平行光。
 * DirectionalLight sun = new DirectionalLight(new Vector3f(1, -1, 0).normalizeLocal());
 * rootNode.addLight(sun);
 * // 第三步：旋转现有灯，天空太阳同步；不受几何体 Static/Dynamic 标记影响。
 * sun.setDirection(new Vector3f(-1, -0.1f, 0).normalizeLocal());
 * // 第四步：手动太阳不覆盖灯或光学 LUT；再恢复自动绑定。
 * settings.setSunMode(SkySettings.SunMode.Manual);
 * settings.getAtmosphere().setSunAnglesDegrees(30, 15);
 * settings.setSunMode(SkySettings.SunMode.Automatic);
 * // 第五步：物理模式由主 FrameGraph 准备 LUT 与空气透视。
 * settings.setMode(SkySettings.Mode.PhysicalAtmosphere);
 * // 第六步：切回纯色释放物理模式资源。所有编辑在应用更新线程执行。
 * settings.setMode(SkySettings.Mode.SolidColor);
 * }</pre>
 */
public final class TestSkyModels extends SimpleApplication implements ActionListener {
    private boolean liveIbl;
    private EnvironmentLightControl lighting;
    private Vector3f initialSh;
    private TextureCubeMap initialMap;
    private int motionFrame;
    private final boolean verify;
    private final SkySettings sky = new SkySettings();
    private final DirectionalLight sun = new DirectionalLight();
    private SkyControl control;
    private FrameBuffer target;
    private ByteBuffer pixels;
    private Path results;
    private float[] baseline;
    private float[] analytic;
    private float[] physical;
    private float[] cube;
    private int phase;
    private int frames;
    private float azimuth = 20;
    private RenderPath path = RenderPath.Forward;

    public TestSkyModels() {
        this(false);
    }

    private TestSkyModels(boolean verify) {
        this.verify = verify;
    }

    public static void main(String[] arguments) {
        boolean verify = Arrays.asList(arguments).contains("--verify");
        TestSkyModels app = new TestSkyModels(verify);
        app.liveIbl = Arrays.asList(arguments).contains("--live-ibl");
        for (int i = 0; i < arguments.length; i++) {
            if (arguments[i].equals("--results")) {
                app.results = Path.of(arguments[++i]);
            } else if (arguments[i].equals("--path")) {
                app.path = RenderPath.valueOf(arguments[++i]);
            }
        }
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(app.path == RenderPath.TiledDeferredGPU
                ? AppSettings.LWJGL_OPENGL43 : AppSettings.LWJGL_OPENGL33);
        if (app.liveIbl) {
            settings.setRenderer(AppSettings.VULKAN_10);
        }
        settings.setAudioRenderer(null);
        settings.setGammaCorrection(false);
        settings.setVSync(false);
        settings.setFrameRate(verify ? -1 : 60);
        settings.setResolution(verify ? 160 : 1000, verify ? 96 : 650);
        settings.setTitle("Sky models: 1 Color / 2 HDR / 3 Analytic / 4 Physical / arrows Sun / M Manual");
        app.setSettings(settings);
        app.setShowSettings(false);
        if (verify) {
            Thread watchdog = new Thread(() -> {
                try {
                    Thread.sleep(180000);
                    System.err.println("SKY_MODELS_TIMEOUT");
                    System.exit(1);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                }
            }, "Sky verification watchdog");
            watchdog.setDaemon(true);
            watchdog.start();
        }
        app.start(verify ? JmeContext.Type.OffscreenSurface : JmeContext.Type.Display);
    }

    @Override
    public void simpleInitApp() {
        setDisplayStatView(false);
        setDisplayFps(false);
        flyCam.setEnabled(!verify);
        viewPort.setRenderPath(path);
        cam.setLocation(new Vector3f(0, 100, 0));
        cam.lookAtDirection(new Vector3f(0, 0.05f, -1), Vector3f.UNIT_Y);
        cam.setFrustumPerspective(60, cam.getWidth() / (float) cam.getHeight(), 1, 100000);
        sky.setColor(new ColorRGBA(0.1f, 0.2f, 0.3f, 1));
        sky.setTexture(constantHdr());
        sky.getAtmosphere().setSunAnglesDegrees(azimuth, 35);
        sun.setDirection(sky.getAtmosphere().getSunDirection().negate());
        sun.setIntensity(20);
        rootNode.addLight(sun);
        // A lower LUT resolution keeps the automated fixture quick; physics is unchanged.
        if (verify) {
            sky.getAtmosphere().setTransmittanceWidth(64);
            sky.getAtmosphere().setTransmittanceHeight(16);
            sky.getAtmosphere().setMultiScatteringSize(8);
            sky.getAtmosphere().setMultiScatteringSamples(8);
            sky.getAtmosphere().setSkyViewWidth(96);
            sky.getAtmosphere().setSkyViewHeight(54);
            sky.getAtmosphere().setAerialPerspectiveSize(16);
        }
        // 第一步：启用天空环境灯，自动跟随上面添加的平行光。
        if (liveIbl) {
            sky.setMode(SkySettings.Mode.Procedural);
        }
        Spatial spatial = SkyFactory.createSky(assetManager, sky, liveIbl);
        lighting = spatial.getControl(EnvironmentLightControl.class);
        control = spatial.getControl(SkyControl.class);
        rootNode.attachChild(spatial);
        block("Near block", new Vector3f(-4, 99, -20), new Vector3f(1, 2, 1));
        block("Far block", new Vector3f(2500, 100, -15000), new Vector3f(1000, 2500, 500));
        if (verify) {
            target = new FrameBuffer(cam.getWidth(), cam.getHeight(), 1);
            target.addColorTexture(new Texture2D(cam.getWidth(), cam.getHeight(), Image.Format.RGBA32F));
            target.setDepthTexture(new Texture2D(cam.getWidth(), cam.getHeight(), Image.Format.Depth24));
            viewPort.setOutputFrameBuffer(target);
            pixels = BufferUtils.createByteBuffer(cam.getWidth() * cam.getHeight() * 16);
        }
        for (int i = 1; i <= 4; i++) {
            inputManager.addMapping("Mode" + i, new KeyTrigger(KeyInput.KEY_1 + i - 1));
            inputManager.addListener(this, "Mode" + i);
        }
        inputManager.addMapping("SunLeft", new KeyTrigger(KeyInput.KEY_LEFT));
        inputManager.addMapping("SunRight", new KeyTrigger(KeyInput.KEY_RIGHT));
        inputManager.addMapping("Manual", new KeyTrigger(KeyInput.KEY_M));
        inputManager.addListener(this, "SunLeft", "SunRight", "Manual");
    }

    private Texture2D constantHdr() {
        return constantHdr(new ColorRGBA(0.6f, 0.12f, 0.04f, 1));
    }

    private Texture2D constantHdr(ColorRGBA color) {
        ByteBuffer bytes = BufferUtils.createByteBuffer(16);
        bytes.asFloatBuffer().put(new float[]{color.r, color.g, color.b, 1});
        Texture2D texture = new Texture2D(new Image(Image.Format.RGBA32F, 1, 1, bytes, ColorSpace.Linear));
        texture.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        texture.setMagFilter(Texture.MagFilter.Bilinear);
        return texture;
    }

    private TextureCubeMap cubeMap() {
        TextureCubeMap texture = new TextureCubeMap(1, 1, Image.Format.RGBA32F);
        for (int face = 0; face < 6; face++) {
            ByteBuffer bytes = BufferUtils.createByteBuffer(16);
            bytes.asFloatBuffer().put(new float[]{0.04f, 0.2f + face * 0.05f, 0.08f, 1});
            texture.getImage().setData(face, bytes);
        }
        texture.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        texture.setMagFilter(Texture.MagFilter.Bilinear);
        return texture;
    }

    private void sixFaces() {
        sky.setPositiveX(constantHdr(new ColorRGBA(0.1f, 0.2f, 0.8f, 1)));
        sky.setNegativeX(constantHdr(new ColorRGBA(0.1f, 0.3f, 0.8f, 1)));
        sky.setPositiveY(constantHdr(new ColorRGBA(0.1f, 0.4f, 0.8f, 1)));
        sky.setNegativeY(constantHdr(new ColorRGBA(0.1f, 0.5f, 0.8f, 1)));
        sky.setPositiveZ(constantHdr(new ColorRGBA(0.1f, 0.6f, 0.8f, 1)));
        sky.setNegativeZ(constantHdr(new ColorRGBA(0.1f, 0.7f, 0.8f, 1)));
        sky.setTextureMode(SkySettings.TextureMode.SixFaces);
    }

    private void block(String name, Vector3f position, Vector3f size) {
        Geometry geometry = new Geometry(name, new Box(size.x, size.y, size.z));
        Material material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        material.setColor("Color", new ColorRGBA(0.3f, 0.3f, 0.3f, 1));
        geometry.setMaterial(material);
        geometry.setLocalTranslation(position);
        rootNode.attachChild(geometry);
    }

    @Override
    public void onAction(String name, boolean pressed, float tpf) {
        if (!pressed) {
            return;
        }
        if (name.startsWith("Mode")) {
            int index = Integer.parseInt(name.substring(4)) - 1;
            sky.setMode(SkySettings.Mode.values()[index]);
        } else if (name.equals("Manual")) {
            sky.setSunMode(sky.getSunMode() == SkySettings.SunMode.Manual
                    ? SkySettings.SunMode.Automatic : SkySettings.SunMode.Manual);
        } else {
            azimuth += name.equals("SunLeft") ? -15 : 15;
            float a = azimuth * FastMath.DEG_TO_RAD;
            float e = 35 * FastMath.DEG_TO_RAD;
            Vector3f towardsSun = new Vector3f(FastMath.cos(a) * FastMath.cos(e), FastMath.sin(e),
                    FastMath.sin(a) * FastMath.cos(e));
            sun.setDirection(towardsSun.negateLocal());
        }
    }

    private void verifyMovingSun() {
        var light = lighting.getLight();
        if (initialSh == null) {
            if (!light.isReady() || lighting.isCapturePending()) {
                return;
            }
            initialSh = light.getShCoeffs()[0].clone();
            initialMap = light.getPrefilteredEnvMap();
        }
        // 第二步：在渲染线程交替更新和暂停，验证分帧过滤不会因间歇运动而停滞。
        if (++motionFrame <= 36) {
            if (motionFrame % 2 == 0) {
                float t = motionFrame / 36f;
                sun.setDirection(new Vector3f(t, -0.9f + t * 0.8f, 1f - t).normalizeLocal());
            }
            return;
        }
        if (lighting.isCapturePending()) {
            return;
        }
        float delta = initialSh.distance(light.getShCoeffs()[0]);
        if (!light.isLiveSkyComplete() || !(delta > 1e-5f) || !Float.isFinite(delta)
                || initialMap == light.getPrefilteredEnvMap()) {
            throw new AssertionError("Incomplete moving sky " + sky.getMode());
        }
        System.out.println("LIVE_IBL_PASS " + sky.getMode() + " delta=" + delta);
        // 第三步：切换到物理大气，重新等待首次完整捕获。
        if (sky.getMode() == SkySettings.Mode.Procedural) {
            sky.setMode(SkySettings.Mode.PhysicalAtmosphere);
            sun.setDirection(new Vector3f(0, -1, 1).normalizeLocal());
            lighting.requestRebake();
            initialSh = null;
            motionFrame = 0;
        } else {
            stop();
        }
    }

    @Override
    public void simpleRender(RenderManager manager) {
        if (liveIbl && verify) {
            verifyMovingSun();
            return;
        }
        if (!verify || ++frames < 4) {
            return;
        }
        if ((phase == 3 || phase == 4) && !physicalReady()) {
            return;
        }
        pixels.clear();
        Renderer renderer = manager.getRenderer();
        renderer.readFrameBufferWithFormat(target, pixels, Image.Format.RGBA32F);
        float[] data = new float[pixels.capacity() / 4];
        pixels.order(ByteOrder.nativeOrder()).asFloatBuffer().get(data);
        for (float value : data) {
            if (!Float.isFinite(value)) {
                throw new AssertionError("Nonfinite sky pixel in phase " + phase);
            }
        }
        save(phase, data);
        if (phase == 0) {
            baseline = data;
            sky.setMode(SkySettings.Mode.Texture);
        } else if (phase == 1) {
            requireDifference(baseline, data, "texture source");
            sky.setMode(SkySettings.Mode.Procedural);
        } else if (phase == 2) {
            analytic = data;
            requireDifference(baseline, data, "analytic source");
            sky.setMode(SkySettings.Mode.PhysicalAtmosphere);
        } else if (phase == 3) {
            physical = data;
            requireDifference(analytic, data, "physical transport");
            Vector3f sample = cam.getScreenCoordinates(new Vector3f(2500, 100, -14500));
            int farPixel = ((int) sample.y * cam.getWidth() + (int) sample.x) * 4;
            int skyPixel = ((cam.getHeight() - 4) * cam.getWidth() + cam.getWidth() / 2) * 4;
            if (data[skyPixel] + data[skyPixel + 1] + data[skyPixel + 2] < 0.00001f
                    || data[farPixel] + data[farPixel + 1] + data[farPixel + 2] < 0.01f) {
                throw new AssertionError("Physical sky or aerial perspective remained uninitialized");
            }
            float aerialChange = Math.abs(data[farPixel] - baseline[farPixel])
                    + Math.abs(data[farPixel + 1] - baseline[farPixel + 1])
                    + Math.abs(data[farPixel + 2] - baseline[farPixel + 2]);
            if (aerialChange < 0.00001f) {
                throw new AssertionError("Distant unshaded block received no aerial perspective");
            }
            sun.setDirection(new Vector3f(-0.3f, -0.05f, 1).normalizeLocal());
        } else if (phase == 4) {
            requireDifference(physical, data, "linked moving sun");
            sky.setMode(SkySettings.Mode.SolidColor);
        } else if (phase == 5) {
            if (manager.isPhysicalSkyReady(viewPort)) {
                throw new AssertionError("Physical viewport resources remained active after switching to Color");
            }
            if (!Arrays.equals(baseline, data)) {
                throw new AssertionError("Color restoration changed raw pixels");
            }
            sky.setTexture(cubeMap());
            sky.setTextureMode(SkySettings.TextureMode.CubeMap);
            sky.setMode(SkySettings.Mode.Texture);
        } else if (phase == 6) {
            cube = data;
            requireDifference(baseline, data, "cube texture");
            sixFaces();
        } else if (phase == 7) {
            requireDifference(cube, data, "six source textures");
            sky.setMode(SkySettings.Mode.SolidColor);
        } else {
            if (manager.isPhysicalSkyReady(viewPort)) {
                throw new AssertionError("Physical viewport resources remained active after source restoration");
            }
            if (!Arrays.equals(baseline, data)) {
                throw new AssertionError("Final color restoration changed raw pixels");
            }
            System.out.println("SKY_MODELS_PASS sources=4 textureLayouts=3 sun=live AP=far-block restoration=exact raw=RGBA32F");
            stop();
        }
        phase++;
        frames = 0;
    }

    private boolean physicalReady() {
        Material material = control.getSkyMaterial();
        if (material.getParam("Physical") == null || !Boolean.TRUE.equals(material.getParam("Physical").getValue())) {
            return false;
        }
        Texture texture = (Texture) material.getParam("SkyView").getValue();
        return texture.getImage().getId() >= 0;
    }

    private static void requireDifference(float[] first, float[] second, String name) {
        double error = 0;
        for (int i = 0; i < first.length; i++) {
            error += Math.abs(first[i] - second[i]);
        }
        if (error / first.length < 0.00001) {
            throw new AssertionError("No image response for " + name);
        }
    }

    private void save(int phase, float[] values) {
        if (results == null) {
            return;
        }
        try {
            Files.createDirectories(results);
            if (phase == 0) {
                String metadata = "{\"width\":" + cam.getWidth() + ",\"height\":" + cam.getHeight()
                        + ",\"format\":\"RGBA32F little-endian\",\"path\":\"" + path
                        + "\",\"phases\":[\"Color\",\"HDRI\",\"Preetham\",\"Physical\",\"PhysicalMovedSun\",\"RestoredColor\",\"CubeMap\",\"SixFaces\",\"FinalColor\"]}";
                Files.writeString(results.resolve("metadata.json"), metadata);
            }
            ByteBuffer bytes = ByteBuffer.allocate(values.length * 4).order(ByteOrder.LITTLE_ENDIAN);
            bytes.asFloatBuffer().put(values);
            Files.write(results.resolve("phase-" + phase + ".rgba32f"), bytes.array());
        } catch (IOException exception) {
            throw new IllegalStateException("Cannot save raw sky verification", exception);
        }
    }
}
