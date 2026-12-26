package jme3test.light;

import com.jme3.app.SimpleApplication;
import com.jme3.input.KeyInput;
import com.jme3.input.controls.ActionListener;
import com.jme3.input.controls.KeyTrigger;
import com.jme3.light.AmbientLight;
import com.jme3.light.DirectionalLight;
import com.jme3.light.SpotLight;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.FastMath;
import com.jme3.math.Vector3f;
import com.jme3.post.WorldSettings;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.RenderPath;
import com.jme3.renderer.queue.RenderQueue;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.control.FogVolume;
import com.jme3.scene.shape.Box;
import com.jme3.shadow.ShadowManager;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.Image;
import com.jme3.util.BufferUtils;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import javax.imageio.ImageIO;

/**
 * Demonstrates global height fog, local fog and per-light geometric shadows.
 * Requires compute and 3D image support. Defaults to OpenGL 4.3. Pass
 * {@code --vulkan} to use the Vulkan backend.
 * Use F to toggle the whole effect, G to toggle global density, 1 and 2 to
 * toggle the two directional lights' volumetric shadows, and 3 for the spot.
 * R cycles through Forward, Deferred, CPU tiled deferred and GPU tiled deferred.
 * Q switches between the automatic grid with 48 slices and 8-pixel cells with
 * 64 slices. A resize discards history. Unsupported devices skip the effect.
 * Settings and controls can be attached before startup or changed on the render thread.
 *
 * <p>Run the interactive example with
 * {@code gradlew :jme3-examples:runExamples -Pexample=jme3test.light.TestVolumetricFog}.
 * Add {@code --args=--verify} to compare GPU readbacks offscreen. Verification
 * checks the effects of three independent shadow switches, global and local
 * density, and byte-identical baseline pixels with empty media or after disable.</p>
 */
public final class TestVolumetricFog extends SimpleApplication {
    private static final RenderPath[] PATHS = {RenderPath.Forward, RenderPath.Deferred,
        RenderPath.TiledDeferredCPU, RenderPath.TiledDeferredGPU};
    private static final int WIDTH = 320;
    private static final int HEIGHT = 192;
    private static final int STAGES = 9;
    private static final int FRAMES_PER_STAGE = 8;
    private static final float GLOBAL_DENSITY = 0.10f;
    private static final float SPOT_SCATTERING = 16f;

    private final boolean verify;
    private final WorldSettings world = new WorldSettings();
    private final ByteBuffer pixels;
    private DirectionalLight sun;
    private DirectionalLight fill;
    private SpotLight spot;
    private FogVolume boxFog;
    private FogVolume ellipsoidFog;
    private int frame;
    private int renderPath;
    private boolean usedGBuffer;
    private byte[] baseline;
    private byte[] previous;

    public TestVolumetricFog() {
        this(false);
    }

    private TestVolumetricFog(boolean verify) {
        this.verify = verify;
        pixels = verify ? BufferUtils.createByteBuffer(WIDTH * HEIGHT * 4) : null;
    }

    public static void main(String[] args) {
        boolean verify = Arrays.asList(args).contains("--verify");
        TestVolumetricFog app = new TestVolumetricFog(verify);
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(Arrays.asList(args).contains("--vulkan")
                ? AppSettings.VULKAN_10 : AppSettings.LWJGL_OPENGL43);
        settings.setAudioRenderer(null);
        settings.setVSync(false);
        settings.setResolution(verify ? WIDTH : 1280, verify ? HEIGHT : 768);
        settings.setTitle("Volumetric Fog");
        app.setSettings(settings);
        app.setShowSettings(false);
        if (verify) {
            Thread timeout = new Thread(() -> {
                try {
                    Thread.sleep(120000);
                    System.err.println("Volumetric fog verification timed out");
                    System.exit(2);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }, "volumetric-fog-timeout");
            timeout.setDaemon(true);
            timeout.start();
            app.start(JmeContext.Type.OffscreenSurface);
        } else {
            app.start();
        }
    }

    @Override
    public void simpleInitApp() {
        // 第一步：在场景根节点挂 WorldSettings。SimpleApplication 会同步给主视口。
        world.setVolumetricFogEnabled(!verify);
        world.setVolumetricFogDensity(GLOBAL_DENSITY);
        world.setVolumetricFogHeightFalloff(0.14f);
        world.setVolumetricFogMaxDistance(32f);
        world.setVolumetricFogAnisotropy(verify ? 0f : 0.45f);
        rootNode.addControl(world);
        rootNode.setShadowMode(RenderQueue.ShadowMode.CastAndReceive);
        viewPort.setBackgroundColor(new ColorRGBA(0.02f, 0.025f, 0.035f, 1f));

        // 第二步：灯光使用原有颜色和照明强度。按灯开启体积阴影。
        // 普通投影仍由 setCastShadow 独立控制，任何方向光都可以投射。
        sun = new DirectionalLight(new Vector3f(-0.15f, -1f, -0.08f).normalizeLocal(),
                verify ? new ColorRGBA(1f, 0f, 0f, 1f) : new ColorRGBA(1.15f, 0.82f, 0.48f, 1f));
        sun.setName("Warm skylight");
        sun.setVolumetricScatteringIntensity(8f);
        sun.setCastVolumetricShadow(true);
        rootNode.addLight(sun);

        fill = new DirectionalLight(new Vector3f(0.28f, -1f, -0.14f).normalizeLocal(),
                verify ? new ColorRGBA(0f, 1f, 0f, 1f) : new ColorRGBA(0.08f, 0.28f, 0.6f, 1f));
        fill.setName("Cool fill");
        fill.setVolumetricScatteringIntensity(4f);
        fill.setCastVolumetricShadow(false);
        rootNode.addLight(fill);

        spot = new SpotLight();
        spot.setName("Blue spotlight");
        spot.setPosition(new Vector3f(0f, 5.6f, 2f));
        spot.setDirection(new Vector3f(0.18f, -1f, -0.35f).normalizeLocal());
        spot.setColor(verify ? new ColorRGBA(0f, 0f, 1f, 1f) : new ColorRGBA(0.20f, 0.55f, 1.1f, 1f));
        spot.setSpotInnerAngle(24f * FastMath.DEG_TO_RAD);
        spot.setSpotOuterAngle(34f * FastMath.DEG_TO_RAD);
        spot.setSpotRange(14f);
        spot.setVolumetricScatteringIntensity(SPOT_SCATTERING);
        spot.setCastVolumetricShadow(true);
        rootNode.addLight(spot);
        rootNode.addLight(new AmbientLight(new ColorRGBA(0.1f, 0.1f, 0.1f, 1f)));

        ShadowManager shadows = renderManager.getShadowManager(viewPort);
        shadows.getSettings(sun).setMapSize(512);
        shadows.getSettings(sun).setShadowDistance(32f);
        shadows.getSettings(fill).setMapSize(512);
        shadows.getSettings(fill).setShadowDistance(32f);
        shadows.getSettings(spot).setMapSize(512);

        Material stone = new Material(assetManager, "Common/MatDefs/Light/Lighting.j3md");
        stone.setBoolean("UseMaterialColors", true);
        stone.setColor("Diffuse", new ColorRGBA(0.45f, 0.42f, 0.38f, 1f));
        stone.setColor("Ambient", ColorRGBA.White);
        stone.setColor("Specular", ColorRGBA.Black);
        addBox(stone, "Floor", new Vector3f(0f, -0.15f, -1f), new Vector3f(6f, 0.15f, 10f));
        addBox(stone, "Far wall", new Vector3f(0f, 2.8f, -9f), new Vector3f(6f, 2.8f, 0.2f));
        addBox(stone, "Roof", new Vector3f(0f, 3.8f, 0.5f), new Vector3f(1.8f, 0.14f, 2.7f));
        addBox(stone, "Roof support", new Vector3f(-1.7f, 1.8f, 0.5f), new Vector3f(0.15f, 1.8f, 0.15f));
        addBox(stone, "Low wall", new Vector3f(2.2f, 0.35f, -2f), new Vector3f(0.65f, 0.35f, 1.6f));
        for (int i = -1; i <= 1; ++i) {
            addBox(stone, "Louvre", new Vector3f(i * 1.25f, 3.8f, -4.6f), new Vector3f(0.24f, 0.14f, 2.0f));
        }

        // 第三步：节点的位置、旋转和缩放决定 FogVolume，无需附加可见网格。
        // 全局密度设为 0 时仍可只显示这些局部雾。
        boxFog = addFog(FogVolume.Shape.Box, new Vector3f(-2f, 0.85f, -2f),
                new Vector3f(1.7f, 0.9f, 2.6f), new ColorRGBA(0.75f, 0.88f, 1f, 1f));
        ellipsoidFog = addFog(FogVolume.Shape.Ellipsoid, new Vector3f(2f, 1.2f, 0f),
                new Vector3f(1.55f, 1.4f, 2f), new ColorRGBA(1f, 0.9f, 0.75f, 1f));

        cam.setLocation(new Vector3f(0f, 2.1f, 8f));
        cam.lookAt(new Vector3f(0f, 1.7f, -3f), Vector3f.UNIT_Y);
        cam.setFrustumPerspective(49f, (float) cam.getWidth() / cam.getHeight(), 0.1f, 40f);
        flyCam.setMoveSpeed(6f);
        if (verify) {
            setDisplayFps(false);
            setDisplayStatView(false);
            flyCam.setEnabled(false);
            viewPort.setGBufferObserver((batch, target) -> usedGBuffer = true);
        } else {
            bind("Toggle volumetric fog", KeyInput.KEY_F,
                    () -> world.setVolumetricFogEnabled(!world.isVolumetricFogEnabled()));
            bind("Toggle global density", KeyInput.KEY_G,
                    () -> world.setVolumetricFogDensity(world.getVolumetricFogDensity() == 0f ? GLOBAL_DENSITY : 0f));
            bind("Toggle warm shadow", KeyInput.KEY_1, () -> sun.setCastVolumetricShadow(!sun.isCastVolumetricShadow()));
            bind("Toggle cool shadow", KeyInput.KEY_2, () -> fill.setCastVolumetricShadow(!fill.isCastVolumetricShadow()));
            bind("Toggle spot shadow", KeyInput.KEY_3, () -> spot.setCastVolumetricShadow(!spot.isCastVolumetricShadow()));
            bind("Change fog grid", KeyInput.KEY_Q, () -> {
                // 第一步：在渲染线程读取当前配置，0 表示自动分辨率。
                boolean automatic = world.getVolumetricFogGridPixelSize() == 0;
                // 第二步：改成 8 像素、64 层，再按 Q 恢复自动分辨率和 48 层。
                world.setVolumetricFogGridPixelSize(automatic ? 8 : 0);
                world.setVolumetricFogGridSizeZ(automatic ? 64 : 48);
            });
            bind("Change render path", KeyInput.KEY_R, () -> {
                renderPath = (renderPath + 1) % PATHS.length;
                viewPort.setRenderPath(PATHS[renderPath]);
                System.out.println("Render path " + PATHS[renderPath]);
            });
        }
    }

    private void bind(String action, int key, Runnable handler) {
        inputManager.addMapping(action, new KeyTrigger(key));
        inputManager.addListener((ActionListener) (name, pressed, tpf) -> {
            if (pressed) {
                handler.run();
            }
        }, action);
    }

    private void addBox(Material material, String name, Vector3f position, Vector3f extent) {
        Geometry geometry = new Geometry(name, new Box(extent.x, extent.y, extent.z));
        geometry.setMaterial(material);
        geometry.setLocalTranslation(position);
        rootNode.attachChild(geometry);
    }

    private FogVolume addFog(FogVolume.Shape shape, Vector3f position, Vector3f extent, ColorRGBA color) {
        Node node = new Node(shape + " fog");
        node.setLocalTranslation(position);
        node.setLocalScale(extent);
        node.rotate(0f, 18f * FastMath.DEG_TO_RAD, 0f);
        FogVolume volume = new FogVolume();
        volume.setShape(shape);
        volume.setDensity(0.27f);
        volume.setEdgeFade(0.3f);
        volume.setColor(color);
        node.addControl(volume);
        rootNode.attachChild(node);
        return volume;
    }

    @Override
    public void simpleUpdate(float tpf) {
        if (!verify || frame % FRAMES_PER_STAGE != 0) {
            return;
        }
        int stage = frame / FRAMES_PER_STAGE % STAGES;
        usedGBuffer = false;
        renderPath = frame / (STAGES * FRAMES_PER_STAGE);
        viewPort.setRenderPath(PATHS[renderPath]);
        // Exercise XY and depth-only resizes, including a partial Z workgroup.
        world.setVolumetricFogGridPixelSize(renderPath == 0 ? 0 : 8);
        world.setVolumetricFogGridSizeZ(renderPath == 2 ? 65 : 48);
        // 在同一个渲染路径内逐项切换。末尾关闭雾并和原始帧逐像素比较。
        world.setVolumetricFogEnabled(stage != 0 && stage != STAGES - 1);
        world.setVolumetricFogDensity(stage >= 6 ? 0f : GLOBAL_DENSITY);
        boxFog.setEnabled(stage == 6);
        ellipsoidFog.setEnabled(stage == 6);
        sun.setCastVolumetricShadow(stage >= 2);
        fill.setCastVolumetricShadow(stage >= 3);
        spot.setVolumetricScatteringIntensity(stage >= 4 ? SPOT_SCATTERING : 0f);
        spot.setCastVolumetricShadow(stage >= 5);
    }

    @Override
    public void simpleRender(RenderManager manager) {
        if (!verify) {
            return;
        }
        int stage = frame / FRAMES_PER_STAGE % STAGES;
        if (++frame % FRAMES_PER_STAGE != 0) {
            return;
        }
        if (renderPath != 0 && !usedGBuffer) {
            throw new AssertionError(PATHS[renderPath] + " did not render the GBuffer");
        }
        byte[] current = readPixels();
        captureVerificationImage(stage, current);
        switch (stage) {
            case 0:
                baseline = current;
                break;
            case 1:
            case 6:
                requireDifference(baseline, current, stage == 1 ? "global fog" : "local fog");
                break;
            case 2:
                requireShadow(previous, current, 0, "warm directional");
                break;
            case 3:
                requireShadow(previous, current, 1, "cool directional");
                break;
            case 4:
                requireDifference(previous, current, "spot scattering");
                break;
            case 5:
                requireShadow(previous, current, 2, "spot");
                break;
            case 7:
                requireBaseline(current, "empty medium");
                System.out.println("VOLUMETRIC FOG EMPTY PASS " + PATHS[renderPath]);
                break;
            case 8:
                requireBaseline(current, "disabled");
                System.out.println("VOLUMETRIC FOG PASS " + PATHS[renderPath]);
                if (renderPath == PATHS.length - 1) {
                    stop();
                }
                break;
            default:
                throw new AssertionError("Unknown verification stage " + stage);
        }
        previous = current;
    }

    private byte[] readPixels() {
        pixels.clear();
        renderer.readFrameBufferWithFormat(viewPort.getOutputFrameBuffer(), pixels, Image.Format.RGBA8);
        byte[] readback = new byte[pixels.capacity()];
        pixels.clear();
        pixels.get(readback);
        return readback;
    }

    private void requireDifference(byte[] first, byte[] second, String caseName) {
        int count = 0;
        for (int i = 0; i < first.length; ++i) {
            if (i % 4 != 3 && Math.abs((first[i] & 255) - (second[i] & 255)) >= 3) {
                ++count;
            }
        }
        if (count < 500) {
            throw new AssertionError(PATHS[renderPath] + " expected visible " + caseName + ": " + count);
        }
    }

    private void requireShadow(byte[] first, byte[] second, int channel, String light) {
        int darker = 0;
        for (int i = channel; i < first.length; i += 4) {
            if ((first[i] & 255) - (second[i] & 255) >= 2) {
                ++darker;
            }
        }
        if (darker < 100) {
            throw new AssertionError(PATHS[renderPath] + " expected " + light + " volume shadow: " + darker);
        }
    }

    private void captureVerificationImage(int stage, byte[] rgba) {
        String directory = System.getProperty("jme3.volumetricFog.verifyCaptureDir");
        if (directory == null || renderPath != 0 || (stage != 0 && stage != 1 && stage != 5 && stage != 6)) {
            return;
        }
        BufferedImage image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < HEIGHT; ++y) {
            for (int x = 0; x < WIDTH; ++x) {
                int offset = (y * WIDTH + x) * 4;
                int rgb = ((rgba[offset] & 255) << 16) | ((rgba[offset + 1] & 255) << 8) | (rgba[offset + 2] & 255);
                image.setRGB(x, HEIGHT - y - 1, rgb);
            }
        }
        try {
            Path target = Path.of(directory);
            Files.createDirectories(target);
            ImageIO.write(image, "png", target.resolve("fog-verification-" + stage + ".png").toFile());
        } catch (IOException failure) {
            throw new IllegalStateException("Unable to write verification image", failure);
        }
    }

    private void requireBaseline(byte[] current, String caseName) {
        if (!Arrays.equals(baseline, current)) {
            throw new AssertionError(PATHS[renderPath] + " changed baseline with " + caseName);
        }
    }

    @Override
    public void handleError(String error, Throwable throwable) {
        if (!verify) {
            super.handleError(error, throwable);
            return;
        }
        System.err.println(error);
        if (throwable != null) {
            throwable.printStackTrace();
        }
        System.exit(1);
    }
}
