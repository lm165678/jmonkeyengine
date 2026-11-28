package jme3test.asset;

import com.jme3.app.SimpleApplication;
import com.jme3.asset.DesktopAssetManager;
import com.jme3.asset.plugins.ClasspathLocator;
import com.jme3.asset.plugins.FileLocator;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.font.BitmapText;
import com.jme3.input.KeyInput;
import com.jme3.input.controls.KeyTrigger;
import com.jme3.material.MatParam;
import com.jme3.material.MatParamTexture;
import com.jme3.material.Material;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Caps;
import com.jme3.renderer.RenderManager;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.Spatial;
import com.jme3.scene.shape.Quad;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.util.BufferUtils;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Properties;
import javax.imageio.ImageIO;

/**
 * Entry point: ordinary DesktopAssetManager loading a J3O with logical texture
 * keys and an SDK-generated DDS registry. Requires a desktop renderer with BC3
 * (S3TC/DXT5) texture support. No SDK classes or application-specific manager are
 * used. Run {@code gradlew :jme3-examples:generatedTextureMappingDemo}; press O to
 * switch generated/source textures and reload, or Escape to exit. Fly-camera
 * controls remain available when opening an external scene.
 *
 * <p>The default fixture writes a red PNG, a deliberately blue BC3 DDS with a
 * complete mip chain, a registry and a J3O under build/generated-texture-mapping.
 * Different colors make asset selection visible; real generated textures should
 * represent their source image. The registry is authored here only to keep the
 * example self-contained. Production applications consume the SDK registry and
 * should retain source files, generated files and the registry together.
 *
 * <p>Automated native verification:
 * {@code gradlew :jme3-examples:generatedTextureMappingSmoke}. It uses an offscreen
 * target, checks default DDS loading, source restoration, unchanged attached
 * textures until reload, logical key preservation, and restored DDS pixels.
 * Existing files outside the generated fixture directory are never modified.
 * To inspect an existing scene, invoke this class with
 * {@code --assets /absolute/project/assets --model Scenes/Example.j3o}.
 * External mode is interactive; --verify uses only the reproducible fixture.
 * Wait for background scene/asset loading to become idle before pressing O in
 * external mode. The input callback changes the policy on the render thread.
 *
 * <pre>{@code
 * // 第一步：使用普通 AssetManager 加载包含原始 PNG/JPG 逻辑键的 J3O。
 * // 默认开启映射；有效登记表选择 DDS，缺失或过期的输出回退源图。
 * DesktopAssetManager manager = (DesktopAssetManager) assetManager;
 * Spatial scene = manager.loadModel("Scene.j3o");
 * rootNode.attachChild(scene);
 * // 第二步：在应用渲染线程关闭映射；这会清缓存，已挂载材质不会热替换。
 * manager.setUseGeneratedTextures(false);
 * // 第三步：移除旧场景并重新加载，即可看到原图。
 * scene.removeFromParent();
 * scene = manager.loadModel("Scene.j3o");
 * rootNode.attachChild(scene);
 * // 第四步：开启后再次重新加载，恢复 DDS；不需要改 J3O 或重新烘焙 GI。
 * manager.setUseGeneratedTextures(true);
 * scene.removeFromParent();
 * scene = manager.loadModel("Scene.j3o");
 * rootNode.attachChild(scene);
 * }</pre>
 */
public final class TestGeneratedTextureMapping extends SimpleApplication {
    private static final String SOURCE = "Textures/color.png";
    private static final String OUTPUT = "Textures/dds/color.png.dds";
    private static final String MODEL = "Scene.j3o";
    private static final int VERIFY_SIZE = 64;
    private boolean verify;
    private Path directory;
    private String model = MODEL;
    private boolean fixture;
    private DesktopAssetManager manager;
    private Spatial scene;
    private BitmapText status;
    private FrameBuffer captureTarget;
    private int frames;
    private int phase;
    private byte[] initialPixels;

    public static void main(String[] args) throws IOException {
        TestGeneratedTextureMapping app = new TestGeneratedTextureMapping();
        for (int index = 0; index < args.length; index++) {
            switch (args[index]) {
                case "--verify":
                    app.verify = true;
                    break;
                case "--assets":
                    app.directory = Path.of(args[++index]).toAbsolutePath().normalize();
                    break;
                case "--model":
                    app.model = args[++index];
                    break;
                default:
                    throw new IllegalArgumentException("Unknown argument: " + args[index]);
            }
        }
        if (app.verify && app.directory != null) {
            throw new IllegalArgumentException("--verify uses the generated fixture; omit --assets");
        }
        app.fixture = app.directory == null;
        if (app.fixture) {
            Path workspace = Path.of("build", "generated-texture-mapping").toAbsolutePath();
            Files.createDirectories(workspace);
            app.directory = Files.createTempDirectory(workspace, "fixture-");
            createTextures(app.directory);
        } else if (!Files.isDirectory(app.directory)) {
            throw new IllegalArgumentException("Missing asset directory: " + app.directory);
        }
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL33);
        settings.setAudioRenderer(null);
        settings.setGammaCorrection(true);
        settings.setResolution(app.verify ? VERIFY_SIZE : 960, app.verify ? VERIFY_SIZE : 640);
        settings.setVSync(false);
        settings.setFrameRate(app.verify ? -1 : 60);
        app.setSettings(settings);
        app.setShowSettings(false);
        if (app.verify) {
            Thread watchdog = new Thread(() -> {
                try {
                    Thread.sleep(60000L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
                System.err.println("GENERATED_TEXTURE_MAPPING_TIMEOUT");
                System.exit(2);
            }, "Generated texture verification timeout");
            watchdog.setDaemon(true);
            watchdog.start();
        }
        app.start(app.verify ? JmeContext.Type.OffscreenSurface : JmeContext.Type.Display);
    }

    @Override
    public void simpleInitApp() {
        if (!renderer.getCaps().contains(Caps.TextureCompressionS3TC)) {
            throw new IllegalStateException("This example requires S3TC/BC3 texture support");
        }
        manager = (DesktopAssetManager) assetManager;
        require(manager.isUseGeneratedTextures(), "New managers must enable generated texture mapping");
        manager.unregisterLocator("/", ClasspathLocator.class);
        manager.registerLocator(directory.toString(), FileLocator.class);
        manager.registerLocator("/", ClasspathLocator.class);
        if (fixture) {
            createScene();
            cam.setLocation(new Vector3f(0f, 0f, 4f));
            cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
            cam.setFrustumPerspective(45f, (float) settings.getWidth() / settings.getHeight(), .1f, 100f);
            flyCam.setEnabled(false);
        }
        reload();
        setDisplayFps(false);
        setDisplayStatView(false);
        inputManager.addMapping("Toggle generated textures", new KeyTrigger(KeyInput.KEY_O));
        inputManager.addListener((com.jme3.input.controls.ActionListener) (name, pressed, tpf) -> {
            if (pressed) {
                manager.setUseGeneratedTextures(!manager.isUseGeneratedTextures());
                reload();
            }
        }, "Toggle generated textures");
        if (verify) {
            guiViewPort.setEnabled(false);
            captureTarget = new FrameBuffer(VERIFY_SIZE, VERIFY_SIZE, 1);
            captureTarget.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.Depth));
            captureTarget.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
            captureTarget.setSrgb(false);
            viewPort.setOutputFrameBuffer(captureTarget);
        } else {
            status = new BitmapText(guiFont);
            status.setLocalTranslation(10f, settings.getHeight() - 10f, 0f);
            guiNode.attachChild(status);
            updateStatus();
        }
    }

    private void createScene() {
        // Fixture creation uses the source once; the exported material keeps its logical key.
        manager.setUseGeneratedTextures(false);
        Geometry rectangle = new Geometry("Logical PNG material", new Quad(2f, 2f));
        rectangle.setLocalTranslation(-1f, -1f, 0f);
        Material material = new Material(manager, "Common/MatDefs/Misc/Unshaded.j3md");
        material.setTexture("ColorMap", manager.loadTexture(SOURCE));
        rectangle.setMaterial(material);
        Node modelRoot = new Node("Generated texture fixture");
        modelRoot.attachChild(rectangle);
        try {
            BinaryExporter.getInstance().save(modelRoot, directory.resolve(MODEL).toFile());
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot write the example fixture", failure);
        }
        manager.setUseGeneratedTextures(true);
    }

    private void reload() {
        if (scene != null) {
            scene.removeFromParent();
        }
        scene = manager.loadModel(model);
        rootNode.attachChild(scene);
        updateStatus();
        System.out.println("MAPPING_LOAD enabled=" + manager.isUseGeneratedTextures()
                + " texture=" + firstTexture(scene));
    }

    private void updateStatus() {
        if (status != null) {
            Texture texture = firstTexture(scene);
            status.setText("O: generated DDS / source, then reload\nGenerated textures: "
                    + manager.isUseGeneratedTextures() + "\nTexture: "
                    + (texture == null ? "none" : texture.getImage().getFormat())
                    + "\nAsset directory: " + directory);
        }
    }

    private static Texture firstTexture(Spatial root) {
        if (root instanceof Geometry) {
            Material material = ((Geometry) root).getMaterial();
            if (material == null) {
                return null;
            }
            for (MatParam parameter : material.getParams()) {
                if (parameter instanceof MatParamTexture) {
                    return ((MatParamTexture) parameter).getTextureValue();
                }
            }
        } else if (root instanceof Node) {
            for (Spatial child : ((Node) root).getChildren()) {
                Texture texture = firstTexture(child);
                if (texture != null) {
                    return texture;
                }
            }
        }
        return null;
    }

    @Override
    public void simpleRender(RenderManager renderManager) {
        if (!verify || ++frames % 6 != 0) {
            return;
        }
        Texture texture = firstTexture(scene);
        require(texture != null && SOURCE.equals(texture.getKey().getName()), "Logical PNG key must survive DDS selection");
        boolean generated = phase != 1;
        require((texture.getImage().getFormat() == Image.Format.DXT5) == generated, "Unexpected texture format");
        if (generated) {
            require(texture.getImage().getMipMapSizes() != null
                    && texture.getImage().getMipMapSizes().length == 4, "DDS must retain all four mip levels");
        }
        ByteBuffer readback = BufferUtils.createByteBuffer(VERIFY_SIZE * VERIFY_SIZE * 4);
        renderer.readFrameBufferWithFormat(captureTarget, readback, Image.Format.RGBA8);
        byte[] pixels = new byte[readback.capacity()];
        readback.get(pixels);
        int center = (VERIFY_SIZE * (VERIFY_SIZE / 2) + VERIFY_SIZE / 2) * 4;
        int red = pixels[center] & 255;
        int blue = pixels[center + 2] & 255;
        require(generated ? blue > 240 && red < 10 : red > 240 && blue < 10, "Rendered pixels must follow texture selection");
        if (phase == 0) {
            initialPixels = pixels;
        } else if (phase == 2) {
            require(Arrays.equals(initialPixels, pixels), "Re-enabled DDS must restore the original image");
            System.out.println("GENERATED_TEXTURE_MAPPING_PASS");
            stop();
            return;
        }
        boolean next = phase == 1;
        manager.setUseGeneratedTextures(next);
        require(firstTexture(scene) == texture, "Changing the policy must leave attached textures intact");
        require((texture.getImage().getFormat() == Image.Format.DXT5) == generated, "Existing texture storage must remain intact");
        phase++;
        reload();
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    @Override
    public void handleError(String message, Throwable failure) {
        failure.printStackTrace();
        System.exit(1);
    }

    private static void createTextures(Path root) throws IOException {
        Path source = root.resolve(SOURCE);
        Path output = root.resolve(OUTPUT);
        Files.createDirectories(source.getParent());
        Files.createDirectories(output.getParent());
        BufferedImage red = new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 8; y++) {
            for (int x = 0; x < 8; x++) {
                red.setRGB(x, y, 0xffff0000);
            }
        }
        ImageIO.write(red, "png", source.toFile());
        writeBlueDds(output);
        Properties manifest = new Properties();
        manifest.setProperty("version", "1");
        manifest.setProperty("example.key", SOURCE);
        manifest.setProperty("example.source", SOURCE);
        manifest.setProperty("example.output", OUTPUT);
        manifest.setProperty("example.sourceHash", sha256(source));
        manifest.setProperty("example.outputHash", sha256(output));
        manifest.setProperty("example.profile", "jsquish:BC3:mips-full:cpu:v1");
        try (OutputStream stream = Files.newOutputStream(root.resolve(".jme-textures.properties"))) {
            manifest.store(stream, "Self-contained generated texture mapping fixture");
        }
    }

    private static void writeBlueDds(Path destination) throws IOException {
        ByteBuffer bytes = ByteBuffer.allocate(128 + 64 + 16 + 16 + 16).order(ByteOrder.LITTLE_ENDIAN);
        bytes.putInt(0x20534444);
        bytes.putInt(124);
        bytes.putInt(0x000a1007);
        bytes.putInt(8);
        bytes.putInt(8);
        bytes.putInt(64);
        bytes.putInt(0);
        bytes.putInt(4);
        for (int reserved = 0; reserved < 11; reserved++) {
            bytes.putInt(0);
        }
        bytes.putInt(32);
        bytes.putInt(4);
        bytes.putInt(0x35545844);
        for (int unused = 0; unused < 5; unused++) {
            bytes.putInt(0);
        }
        bytes.putInt(0x00401008);
        for (int unused = 0; unused < 4; unused++) {
            bytes.putInt(0);
        }
        // Seven BC3 blocks: four at 8x8, then one each at 4x4, 2x2 and 1x1.
        for (int block = 0; block < 7; block++) {
            bytes.put((byte) 255);
            bytes.put((byte) 0);
            for (int index = 0; index < 6; index++) {
                bytes.put((byte) 0);
            }
            bytes.putShort((short) 0x001f);
            bytes.putShort((short) 0);
            bytes.putInt(0);
        }
        Files.write(destination, bytes.array());
    }

    private static String sha256(Path file) throws IOException {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file));
            StringBuilder hex = new StringBuilder();
            for (byte value : digest) {
                hex.append(Character.forDigit((value >>> 4) & 15, 16));
                hex.append(Character.forDigit(value & 15, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException unavailable) {
            throw new AssertionError(unavailable);
        }
    }
}
